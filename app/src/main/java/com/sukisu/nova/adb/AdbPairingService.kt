package com.sukisu.nova.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import com.sukisu.nova.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.EOFException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Stable wireless ADB pairing/connection service modelled after Shizuku and
 * aShell You:
 *  - pairing and connect mDNS run in parallel during pairing so the connect
 *    port is already cached when the pairing code is accepted;
 *  - an already stored key is reused forever and never triggers a new system
 *    pairing (no duplicate "Saltfish" entries, no repeated permission prompts);
 *  - reconnect keeps retrying in the background while wireless debugging is on
 *    and automatically resumes when it is toggled back on;
 *  - the success toast/post-activation commands only run for a fresh
 *    activation, not for every silent watchdog reconnect.
 */
class AdbPairingService : Service() {
    companion object {
        const val ACTION_START = "com.sukisu.nova.adb.START_PAIRING"
        private const val ACTION_RECONNECT = "com.sukisu.nova.adb.RECONNECT_PAIRING"
        private const val ACTION_REPLY = "com.sukisu.nova.adb.REPLY_PAIRING"
        private const val ACTION_DISCONNECT = "com.sukisu.nova.adb.DISCONNECT"
        private const val ACTION_REPAIR = "com.sukisu.nova.adb.REPAIR_PAIRING"
        private const val ACTION_TCP_CONNECT = "com.sukisu.nova.adb.TCP_CONNECT"
        const val KEY_TRANSPORT = "transport"
        const val TRANSPORT_WIRELESS = "wireless"
        const val TRANSPORT_TCP = "tcp"
        const val KEY_TCP_HOST = "tcp_host"
        const val KEY_TCP_PORT = "tcp_port"
        const val DEFAULT_TCP_HOST = "127.0.0.1"
        const val DEFAULT_TCP_PORT = 5555
        const val SAVED_PREFS = "saltfish_adb_saved"
        const val KEY_NEEDS_WIRELESS = "needs_wireless"
        const val KEY_PENDING_CODE = "pending_pair_code"
        const val KEY_CODE_CAPTURED_AT = "code_captured_at"
        private const val KEY_LAST_PAIR_PORT = "last_pair_port"
        private const val EXTRA_PORT = "pairing_port"
        private const val EXTRA_CODE = "pairing_code_extra"
        private const val EXTRA_HOST = "pairing_host_extra"
        const val PREFS = "saltfish_pairing_state"
        fun replyIntent(context: Context, host: String, port: Int, code: String) = Intent(context, AdbPairingService::class.java)
            .setAction(ACTION_REPLY).putExtra(EXTRA_HOST, host).putExtra(EXTRA_PORT, port).putExtra(EXTRA_CODE, code)
        private const val INPUT_CODE = "pairing_code"
        private const val CHANNEL = "saltfish_adb_pairing_v2"
        private const val NOTIFICATION_ID = 721
        fun startIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_START)
        fun reconnectIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_RECONNECT)
        fun disconnectIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_DISCONNECT)
        fun repairIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_REPAIR)
        fun tcpConnectIntent(context: Context, host: String, port: Int) =
            Intent(context, AdbPairingService::class.java)
                .setAction(ACTION_TCP_CONNECT)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)

        @Volatile
        private var activeInstance: AdbPairingService? = null

        /** Called by the accessibility service once a pairing code has been queued. */
        fun notifyPendingCodeQueued() {
            val instance = activeInstance ?: return
            instance.mainHandler.post { instance.maybeSubmitPendingCode() }
        }

        fun isPairingServiceRunning(): Boolean = activeInstance != null

        private val COMMON_LOCAL_ADB_PORTS = intArrayOf(5555, 37373, 42069, 5037)
        private const val MAX_ENDPOINT_TRIES_PER_ROUND = 8
        private const val ENDPOINT_RETRY_COOLDOWN_MS = 20_000L
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pairingMdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
    private var pairingTimeoutJob: Job? = null
    private var connectLoopJob: Job? = null
    private var watchdogJob: Job? = null
    private var verifyingConnection = false
    private var pairingInFlight = false
    @Volatile
    private var discoveredConnect: Pair<String, Int>? = null
    @Volatile
    private var scannedPorts: Set<Int> = emptySet()
    private var portScanJob: Job? = null
    private var lastEphemeralScanAt = 0L
    private val failedEndpoints = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile
    private var lastConnectError: String? = null
    private var connectMdnsLastStart = 0L
    private var wirelessObserver: ContentObserver? = null
    private var autoReconnectReceiver: BroadcastReceiver? = null
    private val autoReconnectRunnable = Runnable { autoReconnectIfNeeded() }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var codePrefsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    private val pairingObserver = Observer<AdbMdns.ServiceEndpoint> { endpoint ->
        when {
            endpoint.port > 0 -> {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                val state = prefs.getString("state", "idle")
                if (state == "searching" || state == "found") {
                    prefs.edit()
                        .putString("found_host", endpoint.host)
                        .putInt("found_port", endpoint.port)
                        .putString("state", "found")
                        .apply()
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, inputNotification(endpoint))
                    maybeSubmitPendingCode()
                }
            }
            endpoint.port == -1 -> {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                if (prefs.getString("state", "idle") == "found") {
                    prefs.edit().remove("found_host").putInt("found_port", -1).putString("state", "searching").apply()
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, searchingNotification())
                }
            }
            endpoint.port == -2 -> {
                // NSD start failures are often transient; retry while the pairing
                // session is still waiting instead of aborting the flow.
                val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                if (state == "searching" || state == "found") {
                    serviceScope.launch {
                        delay(2_000L)
                        val current = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                        if (current == "searching" || current == "found") startPairingMdns()
                    }
                }
            }
        }
    }

    private val connectObserver = Observer<AdbMdns.ServiceEndpoint> { endpoint ->
        val port = endpoint.port
        if (port > 0) {
            discoveredConnect = endpoint.host to port
            failedEndpoints.remove("${endpoint.host}:$port")
            Log.i("SaltfishAdbPairing", "mDNS connect endpoint: ${endpoint.host}:$port")
        }
        // The connection loop picks up discoveredConnect immediately. Never fail
        // a paired device just because a single mDNS resolve attempt timed out:
        // system-reported ports, procfs and the local port scan cover ROMs (and
        // active VPNs) where multicast discovery is blocked.
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        codePrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == KEY_PENDING_CODE || key == KEY_CODE_CAPTURED_AT || key == "state" ||
                key == "found_port" || key == "found_host"
            ) {
                mainHandler.post { maybeSubmitPendingCode() }
            }
        }.also { listener ->
            getSharedPreferences(PREFS, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(listener)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.pairing_notification_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setShowBadge(false)
            },
        )
        wirelessObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                handleWirelessChanged()
            }
        }.also { observer ->
            runCatching {
                contentResolver.registerContentObserver(
                    Settings.Global.getUriFor("adb_wifi_enabled"), false, observer,
                )
            }
        }
        autoReconnectReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_ON -> mainHandler.postDelayed(autoReconnectRunnable, 1_200L)
                    ConnectivityManager.CONNECTIVITY_ACTION -> mainHandler.postDelayed(autoReconnectRunnable, 1_200L)
                }
            }
        }.also { receiver ->
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(ConnectivityManager.CONNECTIVITY_ACTION)
            }
            runCatching {
                ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            }.onFailure { Log.w("SaltfishAdbPairing", "Unable to register auto reconnect receiver", it) }
        }
    }

    /** Screen-on / network-switch silent reconnect, as required by the Android 10+ baseline flow. */
    private fun autoReconnectIfNeeded() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val state = prefs.getString("state", "idle")
        if (state == "connected") {
            // A live session is validated by the watchdog every 15 seconds.
            return
        }
        if (state in setOf("searching", "found", "working")) return
        val hasTcpRecord = prefs.getString(KEY_TRANSPORT, null) == TRANSPORT_TCP || prefs.contains(KEY_TCP_PORT)
        val hasTarget = hasPairedKey() || hasTcpRecord || AdbSavedConnections.savedEndpoints(this).isNotEmpty()
        if (!hasTarget) return
        if (connectLoopJob?.isActive == true || pairingInFlight || verifyingConnection) return
        Log.i("SaltfishAdbPairing", "Screen/network changed while state=$state; silent reconnect")
        beginReconnect()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            null -> {
                // START_STICKY restart with a null intent: rebuild whatever state
                // the foreground service was in instead of abandoning the flow.
                val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                when (state) {
                    "searching", "found", "working" -> {
                        if (hasPairedKey()) beginReconnect() else beginPairingDiscovery(preserveCode = true)
                    }
                    "connecting", "connected", "waiting_wireless" -> beginReconnect()
                    else -> return START_NOT_STICKY
                }
            }
            ACTION_DISCONNECT -> {
                disconnectEverything()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_RECONNECT -> {
                val isReconnect = intent.action == ACTION_RECONNECT
                try {
                    if (isReconnect || hasPairedKey()) {
                        val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                        if (state == "connected" && AdbSessionManager.isConnected()) {
                            startAsForeground(connectedNotification(getString(R.string.activation_connected)))
                            ensureWatchdog()
                        } else if (state == "connecting" && connectLoopJob?.isActive == true) {
                            startAsForeground(workingNotification())
                        } else {
                            beginReconnect()
                        }
                    } else {
                        beginPairingDiscovery()
                    }
                } catch (error: Throwable) {
                    Log.e("SaltfishAdbPairing", "Unable to start wireless pairing", error)
                    finishWithMessage(getString(R.string.pairing_discovery_failed))
                }
            }
            ACTION_TCP_CONNECT -> {
                val host = intent.getStringExtra(EXTRA_HOST).orEmpty().trim().ifBlank { DEFAULT_TCP_HOST }
                val port = intent.getIntExtra(EXTRA_PORT, DEFAULT_TCP_PORT).coerceIn(1, 65535)
                beginTcpConnect(host, port)
            }
            ACTION_REPAIR -> {
                // Only an explicit "重新配对" starts a fresh pairing-code exchange.
                verifyingConnection = false
                pairingInFlight = false
                cancelConnectionJobs()
                getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE).edit().putBoolean("paired", false).apply()
                AdbSavedConnections.clear(this)
                beginPairingDiscovery()
            }
            ACTION_REPLY -> {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                val pairingState = prefs.getString("state", "idle")
                if (pairingInFlight || pairingState !in setOf("searching", "found")) {
                    Log.i("SaltfishAdbPairing", "Ignoring duplicate or stale pairing-code submission")
                    return START_NOT_STICKY
                }
                val code = (intent.getStringExtra(EXTRA_CODE)
                    ?: RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT_CODE)?.toString()).orEmpty().trim()
                val host = intent.getStringExtra(EXTRA_HOST).orEmpty().ifBlank { prefs.getString("found_host", "").orEmpty() }
                val port = intent.getIntExtra(EXTRA_PORT, -1).takeIf { it > 0 } ?: prefs.getInt("found_port", -1)
                if (!code.matches(Regex("\\d{6}"))) {
                    finishWithMessage(getString(R.string.pairing_invalid_input))
                } else if (host.isBlank() || port <= 0) {
                    // The pairing code can be displayed before mDNS has resolved the
                    // pairing service. Queue it and submit automatically once found.
                    prefs.edit()
                        .putString(KEY_PENDING_CODE, code)
                        .putLong(KEY_CODE_CAPTURED_AT, System.currentTimeMillis())
                        .putBoolean("auto_capture_submitted", false)
                        .apply()
                    if (pairingMdns == null) startPairingMdns()
                    startAsForeground(searchingNotification())
                } else {
                    startPairing(host, port, code)
                }
            }
            else -> return START_NOT_STICKY
        }
        val currentState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
        return if (currentState in setOf("searching", "found", "working", "connecting", "connected", "waiting_wireless")) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    /** Starts pairing discovery plus a parallel silent connect-port discovery. */
    private fun beginPairingDiscovery(preserveCode: Boolean = false) {
        verifyingConnection = false
        pairingInFlight = false
        cancelConnectionJobs()
        AdbSessionManager.close()
        stopMdns()
        deactivateShellSession()
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val edit = prefs.edit()
            .putString("state", "searching").putString("result", "")
            .putString(KEY_TRANSPORT, TRANSPORT_WIRELESS)
            .putBoolean("auto_capture_active", true)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").remove("captured_pair_host").putInt("found_port", -1)
        if (!preserveCode) edit.remove(KEY_PENDING_CODE).remove(KEY_CODE_CAPTURED_AT).remove("captured_pair_host")
        edit.apply()
        discoveredConnect = null
        startAsForeground(searchingNotification())
        startPairingMdns()
        // aShell You / Shizuku discover both services at once. Even before pairing
        // succeeds, the connect port of adbd is cached so post-pair connection
        // does not have to wait for a second mDNS round.
        startConnectMdns()
        pairingTimeoutJob?.cancel()
        pairingTimeoutJob = serviceScope.launch {
            delay(120_000L)
            val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
            if (state == "searching" || state == "found") {
                finishWithMessage(getString(R.string.pairing_search_timeout))
            }
        }
    }

    private fun startPairingMdns() {
        pairingMdns?.stop()
        pairingMdns = AdbMdns(this, AdbMdns.TLS_PAIRING, pairingObserver).also { it.start() }
    }

    private fun startConnectMdns() {
        val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
        if (state == "connected" || state == "waiting_wireless") return
        connectMdns?.stop()
        connectMdns = AdbMdns(this, AdbMdns.TLS_CONNECT, connectObserver).also { it.start() }
        connectMdnsLastStart = System.currentTimeMillis()
    }

    private fun stopMdns() {
        pairingMdns?.stop()
        connectMdns?.stop()
        pairingMdns = null
        connectMdns = null
    }

    private fun hasPairedKey(): Boolean =
        getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE).getBoolean("paired", false)

    private fun transport(): String = getSharedPreferences(PREFS, MODE_PRIVATE)
        .getString(KEY_TRANSPORT, TRANSPORT_WIRELESS) ?: TRANSPORT_WIRELESS

    /** Android 10 and below always use classic TCP; Android 11+ can opt into the TCP fallback. */
    private fun isTcpMode(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || transport() == TRANSPORT_TCP

    private fun isWirelessDebuggingEnabled(): Boolean = runCatching {
        Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)

    private fun savedTcpEndpoint(): Pair<String, Int> {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val host = prefs.getString(KEY_TCP_HOST, null)?.trim().orEmpty().ifBlank { DEFAULT_TCP_HOST }
        val port = prefs.getInt(KEY_TCP_PORT, DEFAULT_TCP_PORT).let { if (it in 1..65535) it else DEFAULT_TCP_PORT }
        return host to port
    }

    private fun beginTcpConnect(host: String, port: Int) {
        verifyingConnection = false
        pairingInFlight = false
        cancelConnectionJobs()
        stopMdns()
        AdbSessionManager.close()
        deactivateShellSession()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_TRANSPORT, TRANSPORT_TCP)
            .putString(KEY_TCP_HOST, host)
            .putInt(KEY_TCP_PORT, port)
            .putString("state", "connecting")
            .putString("result", getString(R.string.pairing_working_text))
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").remove("captured_pair_host").putInt("found_port", -1)
            .apply()
        discoveredConnect = null
        startAsForeground(workingNotification())
        startConnectLoop()
    }

    private fun savedEndpoint(): Pair<String, Int>? =
        AdbSavedConnections.savedEndpoints(this).firstOrNull()

    private fun saveEndpoint(host: String, port: Int) {
        AdbSavedConnections.saveVerified(this, host, port)
    }

    private fun cancelConnectionJobs() {
        pairingTimeoutJob?.cancel()
        pairingTimeoutJob = null
        connectLoopJob?.cancel()
        connectLoopJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        portScanJob?.cancel()
        portScanJob = null
    }

    /** Reuses the stored key and reconnects; never starts a new system pairing. */
    private fun beginReconnect() {
        verifyingConnection = false
        pairingInFlight = false
        cancelConnectionJobs()
        portScanJob?.cancel()
        portScanJob = null
        scannedPorts = emptySet()
        lastEphemeralScanAt = 0L
        failedEndpoints.clear()
        lastConnectError = null
        stopMdns()
        AdbSessionManager.close()
        deactivateShellSession()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "connecting").putString("result", getString(R.string.pairing_connecting))
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").remove("captured_pair_host").putInt("found_port", -1).apply()
        startAsForeground(if (isTcpMode()) workingNotification() else postPairingNotification())
        if (isTcpMode()) {
            // Android 10 / explicit TCP fallback: do not depend on adb_wifi_enabled.
            discoveredConnect = savedTcpEndpoint()
            startConnectLoop()
            return
        }
        if (!isWirelessDebuggingEnabled()) {
            setWaitingWireless()
            return
        }
        discoveredConnect = savedEndpoint()
        startConnectLoop()
    }

    /**
     * One long-lived retry loop for both first connection after pairing and
     * transparent reconnects. It keeps the service alive and automatically
     * resumes when Wireless debugging is turned back on.
     */
    private fun startConnectLoop() {
        connectLoopJob?.cancel()
        connectLoopJob = serviceScope.launch {
            val tcpMode = isTcpMode()
            var round = 0
            val startedAt = System.currentTimeMillis()
            while (isActive) {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                val state = prefs.getString("state", "idle")
                if (state == "connected") return@launch
                if (!tcpMode && !isWirelessDebuggingEnabled()) {
                    if (state != "waiting_wireless") setWaitingWireless()
                    delay(1_500L)
                    continue
                }
                if (state == "waiting_wireless" || state == "failed" || state == "idle") {
                    prefs.edit()
                        .putString("state", "connecting")
                        .putString("result", getString(R.string.pairing_connecting))
                        .putBoolean(KEY_NEEDS_WIRELESS, false)
                        .apply()
                    startAsForeground(
                        if (!tcpMode && hasPairedKey()) postPairingNotification()
                        else workingNotification(),
                    )
                }
                if (prefs.getString("state", "idle") != "connecting") {
                    delay(500L)
                    continue
                }

                val now = System.currentTimeMillis()
                // Keep mDNS discovery alive and refresh it periodically. The
                // candidate list below still works if multicast is blocked.
                if (!tcpMode && (connectMdns == null || now - connectMdnsLastStart > 12_000L)) {
                    startConnectMdns()
                }
                // Last-resort localhost scan, run at most once every 6 seconds
                // while waiting. procfs / system properties are usually enough.
                if (!tcpMode && portScanJob?.isActive != true &&
                    now - lastEphemeralScanAt > 6_000L && now - startedAt > 1_200L
                ) {
                    lastEphemeralScanAt = now
                    val excludedPort = pairingPortToExclude()
                    portScanJob = serviceScope.launch {
                        val found = AdbLocalEndpointFinder.scanEphemeralPorts(
                            excludePort = excludedPort,
                        )
                        scannedPorts = found.toSet()
                        if (found.isNotEmpty()) {
                            Log.i("SaltfishAdbPairing", "Local port scan found ${found.size} open port(s)")
                        }
                    }
                }

                if (!verifyingConnection) {
                    val candidates = buildConnectCandidates(tcpMode)
                    var openTried = 0
                    for ((host, port) in candidates) {
                        if (!isActive) return@launch
                        if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle") == "connected") {
                            return@launch
                        }
                        // A pairing listener is never a Shell connect endpoint.
                        if (!tcpMode && port == pairingPortToExclude()) continue
                        if (!AdbLocalEndpointFinder.isPortOpen(host, port, 180)) continue
                        if (!tcpMode && isEndpointCoolingDown(host, port)) continue
                        if (openTried >= MAX_ENDPOINT_TRIES_PER_ROUND) break
                        openTried++
                        verifyingConnection = true
                        val result = runCatching { connectAndVerify(host, port) }
                        verifyingConnection = false
                        result.exceptionOrNull()?.let {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                        }
                        val uid = result.getOrNull()
                        if (uid == 2000) {
                            onVerified(uid, host, port)
                            return@launch
                        }
                        val error = result.exceptionOrNull()
                        lastConnectError = error?.message?.take(160)
                        Log.w("SaltfishAdbPairing", "ADB endpoint $host:$port rejected", error)
                        markEndpointFailed(host, port)
                    }
                    round++
                    if (round % 8 == 0) {
                        Log.i(
                            "SaltfishAdbPairing",
                            "Still waiting for ADB connect endpoint (${System.currentTimeMillis() - startedAt}ms, " +
                                "candidates=${candidates.size}, lastError=$lastConnectError)",
                        )
                    }
                }
                delay(if (round <= 2) 700L else 1_200L)
            }
        }
    }

    private fun buildConnectCandidates(tcpMode: Boolean): List<Pair<String, Int>> {
        val list = LinkedHashSet<Pair<String, Int>>()
        if (tcpMode) {
            // Classic ADB TCP: saved host:port first, then the requested/default
            // localhost:5555. Never reuse a wireless pairing port as a connect endpoint.
            discoveredConnect?.let { list.add(it) }
            list.add(savedTcpEndpoint())
            AdbSavedConnections.savedEndpoints(this).forEach { list.add(it) }
            return list.toList()
        }
        val excluded = pairingPortToExclude()
        fun addPort(port: Int) {
            if (port in 1..65535 && port != excluded) list.add("127.0.0.1" to port)
        }
        discoveredConnect?.takeIf { it.second > 0 }?.let { list.add(it) }
        AdbSavedConnections.savedEndpoints(this).forEach {
            if (it.second != excluded) list.add(it)
        }
        // 1) system-reported connect port (Settings.Global / SystemProperties / getprop)
        AdbLocalEndpointFinder.systemReportedPorts(this).forEach(::addPort)
        // 2) exact listening ports from procfs (works when mDNS and settings are blocked)
        AdbLocalEndpointFinder.procfsListeningPorts().forEach(::addPort)
        // 3) open ports found by the non-blocking localhost scan
        scannedPorts.forEach(::addPort)
        // 4) well-known adb ports, still gated by a real TLS + UID 2000 check
        COMMON_LOCAL_ADB_PORTS.forEach(::addPort)
        return list.toList()
    }

    private fun pairingPortToExclude(): Int =
        getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_LAST_PAIR_PORT, -1)

    private fun endpointKey(host: String, port: Int): String = "$host:$port"

    private fun isEndpointCoolingDown(host: String, port: Int): Boolean {
        val at = failedEndpoints[endpointKey(host, port)] ?: return false
        if (System.currentTimeMillis() - at > ENDPOINT_RETRY_COOLDOWN_MS) {
            failedEndpoints.remove(endpointKey(host, port))
            return false
        }
        return true
    }

    private fun markEndpointFailed(host: String, port: Int) {
        failedEndpoints[endpointKey(host, port)] = System.currentTimeMillis()
    }

    private fun maybeSubmitPendingCode() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val state = prefs.getString("state", "idle")
        if (state !in setOf("searching", "found")) return
        val code = prefs.getString(KEY_PENDING_CODE, null)?.trim().orEmpty()
        if (!code.matches(Regex("\\d{6}"))) return
        val host = prefs.getString("found_host", "").orEmpty().trim()
        val port = prefs.getInt("found_port", -1)
        if (host.isBlank() || port <= 0) return
        if (pairingInFlight) return
        if (state == "searching") {
            prefs.edit().putString("state", "found").apply()
        }
        startPairing(host, port, code)
    }

    private fun startPairing(host: String, port: Int, code: String) {
        if (pairingInFlight) return
        pairingInFlight = true
        pairingTimeoutJob?.cancel()
        pairingMdns?.stop()
        pairingMdns = null
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "working")
            .putString("result", "")
            .putString("found_host", host)
            .putInt("found_port", port)
            .putInt(KEY_LAST_PAIR_PORT, port)
            .putBoolean("auto_capture_submitted", true)
            .apply()
        startAsForeground(workingNotification())
        serviceScope.launch {
            val keyPrefs = getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE)
            val key = AdbKeyHolder.get(PreferenceAdbKeyStore(keyPrefs), "Saltfish Shell")
            val result = runCatching {
                pairAtEndpoint(host, port, code, key)
            }
            result.exceptionOrNull()?.let {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
            pairingInFlight = false
            if (result.isSuccess && result.getOrDefault(false)) {
                // The key is now registered with the system adbd. Record it so
                // future starts skip pairing and reconnect directly.
                getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE).edit().putBoolean("paired", true).commit()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_TRANSPORT, TRANSPORT_WIRELESS)
                    .putString("state", "connecting")
                    .putString("result", getString(R.string.pairing_connecting))
                    .remove(KEY_PENDING_CODE)
                    .remove(KEY_CODE_CAPTURED_AT)
                    .remove("found_host").remove("captured_pair_host").putInt("found_port", -1)
                    .putBoolean("auto_capture_submitted", false)
                    .apply()
                startAsForeground(postPairingNotification())
                // System adbd may re-advertise its connect service after accepting
                // the pairing key. Restart connect discovery fresh and clear any
                // cached/cooldown endpoints so the first attempt is immediate.
                discoveredConnect = null
                scannedPorts = emptySet()
                failedEndpoints.clear()
                lastEphemeralScanAt = 0L
                lastConnectError = null
                connectMdns?.stop()
                connectMdns = null
                startConnectMdns()
                startConnectLoop()
            } else {
                val reason = result.exceptionOrNull()?.let { error ->
                    Log.w("SaltfishAdbPairing", "Pairing failed", error)
                    pairingFailureMessage(error)
                } ?: getString(R.string.pairing_failed)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .remove(KEY_PENDING_CODE).remove(KEY_CODE_CAPTURED_AT)
                    .putBoolean("auto_capture_submitted", false).apply()
                finishWithMessage(reason)
            }
        }
    }

    /**
     * Tries 127.0.0.1 first (matches Shizuku) and falls back to the Wi-Fi IP
     * captured from the system pairing dialog, which covers OEMs where adbd's
     * pairing listener is reachable only through the LAN address.
     */
    private fun pairAtEndpoint(host: String, port: Int, code: String, key: AdbKey): Boolean {
        val first = runCatching { AdbPairingClient(host, port, code, key).use { it.start() } }
        if (first.isSuccess && first.getOrDefault(false)) return true
        val firstError = first.exceptionOrNull()
        val captured = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString("captured_pair_host", null)?.trim().orEmpty()
        val isLoopback = host == "127.0.0.1" || host.equals("localhost", ignoreCase = true)
        if (isLoopback && captured.isNotBlank() && captured != "127.0.0.1" && captured != host) {
            Log.i("SaltfishAdbPairing", "Loopback pairing failed, retrying captured LAN host")
            val second = runCatching { AdbPairingClient(captured, port, code, key).use { it.start() } }
            if (second.isSuccess && second.getOrDefault(false)) return true
            throw (second.exceptionOrNull() ?: firstError ?: IllegalStateException("Pairing failed"))
        }
        if (first.isSuccess) return first.getOrDefault(false)
        throw (firstError ?: IllegalStateException("Pairing failed"))
    }

    private fun pairingFailureMessage(error: Throwable): String = when (error) {
        is AdbInvalidPairingCodeException -> getString(R.string.pairing_wrong_code)
        is SSLException, is EOFException -> getString(R.string.pairing_wrong_port_error)
        is ConnectException, is UnknownHostException -> getString(R.string.pairing_connect_error)
        is SocketTimeoutException -> getString(R.string.pairing_timeout_error)
        else -> getString(
            R.string.pairing_failed_detail,
            error.message?.take(120)?.ifBlank { error.javaClass.simpleName }
                ?: error.javaClass.simpleName,
        )
    }

    private suspend fun connectAndVerify(host: String, port: Int): Int {
        val keyPrefs = getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE)
        val key = AdbKeyHolder.get(PreferenceAdbKeyStore(keyPrefs), "Saltfish Shell")
        val client = AdbClient(host, port, key)
        try {
            client.connect()
            val output = StringBuilder()
            client.shellCommand("id -u") { bytes -> output.append(String(bytes, Charsets.UTF_8)) }
            val uid = output.toString().trim().toIntOrNull()
                ?: error("ADB Shell did not return a valid UID")
            check(uid == 2000) { getString(R.string.pairing_unexpected_uid, uid) }
            AdbSessionManager.install(client)
            return uid
        } catch (error: Throwable) {
            client.close()
            throw error
        }
    }

    private fun onVerified(uid: Int, host: String, port: Int) {
        val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        val wasActive = activationPrefs.getBoolean("activated", false) && AdbSessionManager.isConnected()
        saveEndpoint(host, port)
        discoveredConnect = host to port
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_LAST_PAIR_PORT).apply()
        val bootCount = currentBootCount()
        activationPrefs.edit()
            .putBoolean("activated", true)
            .putString("backend", "adb_shell")
            .putInt("shell_uid", uid)
            .apply()
        // Reconnecting continues the counter instead of restarting it.
        ShellUptime.start(activationPrefs, bootCount)
        // Fresh activation shows the toast and runs post-activation commands;
        // silent reconnects stay quiet instead of repeatedly asking for permission.
        ShellPostActivation.runAsync(this, showToast = !wasActive)
        connectLoopJob?.cancel()
        connectLoopJob = null
        finishWithMessage(getString(R.string.activation_connected), success = true)
        ensureWatchdog()
    }

    /** Keeps the verified session healthy and quietly reconnects after drops. */
    private fun ensureWatchdog() {
        if (watchdogJob?.isActive == true) return
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(15_000L)
                val currentState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                if (currentState != "connected") return@launch
                if (AdbSessionManager.isConnected() && AdbSessionManager.ping()) continue
                delay(800L)
                if (AdbSessionManager.isConnected() && AdbSessionManager.ping()) continue
                Log.i("SaltfishAdbPairing", "ADB session dropped; reconnecting silently")
                AdbSessionManager.close()
                deactivateShellSession()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("state", "connecting")
                    .putString("result", "连接已断开，正在后台自动重连…")
                    .putBoolean(KEY_NEEDS_WIRELESS, false)
                    .apply()
                startAsForeground(workingNotification())
                if (!isTcpMode() && !isWirelessDebuggingEnabled()) {
                    setWaitingWireless()
                } else {
                    if (isTcpMode()) discoveredConnect = savedTcpEndpoint()
                    startConnectLoop()
                }
                return@launch
            }
        }
    }

    private fun handleWirelessChanged() {
        if (isTcpMode()) return
        val wirelessOn = isWirelessDebuggingEnabled()
        val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
        if (!wirelessOn) {
            if (state in setOf("searching", "found", "working", "connecting", "connected")) {
                if (state == "connected") {
                    AdbSessionManager.close()
                    deactivateShellSession()
                }
                setWaitingWireless()
            }
        } else if (state == "waiting_wireless" || (state == "failed" && getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_NEEDS_WIRELESS, false))) {
            if (hasPairedKey()) {
                if (connectLoopJob?.isActive != true) beginReconnect()
            } else {
                // Resume a pairing session where the user left off: keep any
                // captured code and immediately re-discover pairing + connect.
                beginPairingDiscovery(preserveCode = true)
            }
        }
    }

    private fun setWaitingWireless() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val oldState = prefs.getString("state", "idle")
        val pairingFlow = !hasPairedKey() || oldState in setOf("searching", "found", "working")
        connectMdns?.stop(); connectMdns = null
        pairingMdns?.stop(); pairingMdns = null
        verifyingConnection = false
        prefs.edit()
            .putString("state", "waiting_wireless")
            .putString("result", "无线调试未打开，请打开系统“无线调试”，打开后会自动继续。")
            .putBoolean(KEY_NEEDS_WIRELESS, true)
            .putBoolean("auto_capture_active", pairingFlow)
            .putBoolean("auto_capture_submitted", false)
            .apply()
        startAsForeground(waitingWirelessNotification())
    }

    private fun disconnectEverything() {
        verifyingConnection = false
        pairingInFlight = false
        cancelConnectionJobs()
        AdbSessionManager.close()
        stopMdns()
        deactivateShellSession()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "idle").putString("result", "")
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove(KEY_PENDING_CODE).remove(KEY_CODE_CAPTURED_AT)
            .remove("found_host").putInt("found_port", -1).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun currentBootCount(): Int = runCatching {
        Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    /**
     * Drops the "activated" marker and folds the finished run into the uptime
     * total, so the counter pauses instead of restarting from zero.
     */
    private fun deactivateShellSession() {
        val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        ShellUptime.stop(activationPrefs)
        activationPrefs.edit()
            .putBoolean("activated", false)
            .remove("backend")
            .remove("shell_uid")
            .apply()
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun searchingNotification(): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle(getString(R.string.pairing_searching_title))
            .setContentText(getString(R.string.pairing_searching_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .setPriority(Notification.PRIORITY_HIGH)
            .build()

    private fun inputNotification(endpoint: AdbMdns.ServiceEndpoint): Notification {
        val replyIntent = Intent(this, AdbPairingService::class.java)
            .setAction(ACTION_REPLY)
            .putExtra(EXTRA_HOST, endpoint.host)
            .putExtra(EXTRA_PORT, endpoint.port)
        val pending = PendingIntent.getForegroundService(
            this, endpoint.port, replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
        )
        val input = RemoteInput.Builder(INPUT_CODE)
            .setLabel(getString(R.string.pairing_input_hint))
            .build()
        val action = Notification.Action.Builder(
            null, getString(R.string.pairing_enter_code), pending,
        ).addRemoteInput(input).build()
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle(getString(R.string.pairing_service_found_title))
            .setContentText(getString(R.string.pairing_service_found_text))
            .addAction(action)
            .setContentIntent(openAppPendingIntent())
            .setOngoing(true)
            .setPriority(Notification.PRIORITY_HIGH)
            .build()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(this, Class.forName("com.sukisu.nova.ui.MainActivity"))
        return PendingIntent.getActivity(
            this, 722, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun workingNotification(): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle(getString(R.string.pairing_working_title))
            .setContentText(getString(R.string.pairing_working_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .build()

    /** Shown after the pairing code was accepted: no more pairing, only Shell grant. */
    private fun postPairingNotification(): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle(getString(R.string.pairing_post_pair_title))
            .setContentText(getString(R.string.pairing_post_pair_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .build()

    private fun waitingWirelessNotification(): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle("需要打开无线调试")
            .setContentText("打开系统“无线调试”后会自动继续连接，无需重新配对。")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .build()

    private fun connectedNotification(message: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle(getString(R.string.activation_connected))
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .build()

    private fun finishWithMessage(message: String, success: Boolean = false, needsWireless: Boolean = false) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", if (success) "connected" else "failed")
            .putString("result", message)
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_start_pending", false)
            .putBoolean(KEY_NEEDS_WIRELESS, needsWireless)
            .apply()
        pairingTimeoutJob?.cancel()
        if (success) {
            presentingStopDiscovery()
            startAsForeground(connectedNotification(message))
        } else {
            presentingStopDiscovery()
            cancelConnectionJobs()
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).notify(
                NOTIFICATION_ID,
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_saltfish)
                    .setContentTitle(getString(R.string.pairing_result_title))
                    .setContentText(message)
                    .setAutoCancel(true)
                    .build(),
            )
            stopSelf()
        }
    }

    private fun presentingStopDiscovery() {
        pairingMdns?.stop()
        connectMdns?.stop()
        pairingMdns = null
        connectMdns = null
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        codePrefsListener?.let { listener ->
            runCatching {
                getSharedPreferences(PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
        codePrefsListener = null
        wirelessObserver?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        wirelessObserver = null
        mainHandler.removeCallbacks(autoReconnectRunnable)
        autoReconnectReceiver?.let { runCatching { unregisterReceiver(it) } }
        autoReconnectReceiver = null
        pairingMdns?.stop()
        connectMdns?.stop()
        pairingMdns = null
        connectMdns = null
        // Do not tear down an established ADB Shell session here. The service may
        // be recreated by the system while the verified session in AdbSessionManager
        // is still alive; only an explicit disconnect should drop it.
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}