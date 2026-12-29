package com.sukisu.nova.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.Observer
import com.sukisu.nova.R
import com.sukisu.nova.adbplugin.AdbPluginManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Shizuku-style one-shot wireless ADB activation.
 *
 * Flow:
 *  1. (only when no key exists or the user explicitly re-pairs) discover the
 *     system pairing service, take the six-digit code, pair the ADB key and
 *     stop discovery.
 *  2. Immediately connect once with that exact same key instance, verifying
 *     real UID 2000 Shell permission, then show "已激活 · 工作中".
 *
 * There is deliberately NO screen-on/network reconnect loop and NO saved device
 * records. Once connected the foreground service holds the verified session
 * until the user manually disconnects; a lightweight keepalive only verifies
 * the existing socket and never tears it down for ordinary command errors.
 */
class AdbPairingService : Service() {
    companion object {
        const val ACTION_START = "com.sukisu.nova.adb.START_PAIRING"
        private const val ACTION_RECONNECT = "com.sukisu.nova.adb.RECONNECT_PAIRING"
        private const val ACTION_HOLD = "com.sukisu.nova.adb.HOLD_CONNECTED"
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
        const val KEY_NEEDS_WIRELESS = "needs_wireless"
        const val KEY_PENDING_CODE = "pending_pair_code"
        const val KEY_CODE_CAPTURED_AT = "code_captured_at"
        private const val KEY_LAST_PAIR_PORT = "last_pair_port"
        private const val EXTRA_PORT = "pairing_port"
        private const val EXTRA_CODE = "pairing_code_extra"
        private const val EXTRA_HOST = "pairing_host_extra"
        const val PREFS = "saltfish_pairing_state"
        private const val INPUT_CODE = "pairing_code"
        private const val CHANNEL = "saltfish_adb_pairing_v2"
        private const val NOTIFICATION_ID = 721

        private const val CONNECT_ATTEMPT_TIMEOUT_MS = 30_000L
        private const val TCP_CONNECT_TIMEOUT_MS = 18_000L
        private const val PAIRING_DISCOVERY_TIMEOUT_MS = 120_000L
        private const val ENDPOINT_RETRY_COOLDOWN_MS = 6_000L
        private const val MAX_ENDPOINT_TRIES_PER_ROUND = 8
        private val COMMON_LOCAL_ADB_PORTS = intArrayOf(5555, 37373, 42069, 5037)

        private const val ADB_KEY_PREFS = "saltfish_adb_keys"

        fun replyIntent(context: Context, host: String, port: Int, code: String) = Intent(context, AdbPairingService::class.java)
            .setAction(ACTION_REPLY).putExtra(EXTRA_HOST, host).putExtra(EXTRA_PORT, port).putExtra(EXTRA_CODE, code)
        fun startIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_START)
        fun holdIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_HOLD)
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
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun pluginReady(): Boolean = AdbPluginManager.quickCompatibilityError() == 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pairingMdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
    private var pairingTimeoutJob: Job? = null
    private var connectJob: Job? = null
    private var portScanJob: Job? = null
    private var keepAliveJob: Job? = null
    private var verifyingConnection = false
    private var pairingInFlight = false
    private var connectMdnsLastStart = 0L
    private var lastEphemeralScanAt = 0L
    @Volatile
    private var discoveredConnect: Pair<String, Int>? = null
    @Volatile
    private var scannedPorts: Set<Int> = emptySet()
    private val failedEndpoints = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private var codePrefsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    private val pairingObserver = Observer<AdbMdns.ServiceEndpoint> { endpoint ->
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val state = prefs.getString("state", "idle")
        when {
            endpoint.port > 0 && (state == "searching" || state == "found") -> {
                prefs.edit()
                    .putString("found_host", endpoint.host)
                    .putInt("found_port", endpoint.port)
                    .putString("state", "found")
                    .apply()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, inputNotification(endpoint))
                maybeSubmitPendingCode()
            }
            endpoint.port == -1 && state == "found" -> {
                prefs.edit().remove("found_host").putInt("found_port", -1).putString("state", "searching").apply()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, searchingNotification())
            }
            endpoint.port == -2 && (state == "searching" || state == "found") -> {
                // mDNS start can be transiently unavailable; one delayed retry
                // (never a persistent reconnect loop).
                serviceScope.launch {
                    delay(2_000L)
                    val current = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                    if (current == "searching" || current == "found") startPairingMdns()
                }
            }
        }
    }

    private val connectObserver = Observer<AdbMdns.ServiceEndpoint> { endpoint ->
        if (endpoint.port > 0) {
            discoveredConnect = endpoint.host to endpoint.port
            failedEndpoints.remove("${endpoint.host}:${endpoint.port}")
            Log.i("SaltfishAdbPairing", "mDNS connect endpoint: ${endpoint.host}:${endpoint.port}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        codePrefsListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val safeIntent = intent ?: Intent()
        when (safeIntent.action ?: ACTION_START) {
            ACTION_DISCONNECT -> {
                disconnectEverything()
                return START_NOT_STICKY
            }
            ACTION_HOLD -> {
                // Moonbow-style startup already detected the port, paired if
                // needed, connected and verified UID 2000. Only keep the verified
                // transport alive in the foreground until the user disconnects.
                runCatching {
                    startAsForeground(connectedNotification(getString(R.string.activation_connected)))
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString("state", "connected")
                        .putString("result", getString(R.string.activation_connected))
                        .putBoolean(KEY_NEEDS_WIRELESS, false)
                        .apply()
                    startKeepAlive()
                }
            }
            ACTION_START -> {
                val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
                if (activationPrefs.getBoolean("activated", false) &&
                    activationPrefs.getString("backend", "") == "adb_shell" &&
                    AdbSessionManager.isConnected() &&
                    runCatching { ShellActivation.isActive(this) }.getOrDefault(false)
                ) {
                    startAsForeground(connectedNotification(getString(R.string.activation_connected)))
                    startKeepAlive()
                } else {
                    dispatchStartOrReconnect(isStart = true)
                }
            }
            ACTION_RECONNECT -> {
                dispatchStartOrReconnect(isStart = false)
            }
            ACTION_TCP_CONNECT -> {
                val host = safeIntent.getStringExtra(EXTRA_HOST).orEmpty().trim().ifBlank { DEFAULT_TCP_HOST }
                val port = safeIntent.getIntExtra(EXTRA_PORT, DEFAULT_TCP_PORT).coerceIn(1, 65535)
                beginTcpConnect(host, port)
            }
            ACTION_REPAIR -> {
                // An explicit re-pair always starts with a fresh key (both main app and plugin).
                cancelJobs()
                stopMdns()
                AdbSessionManager.close()
                deactivateShellSession()
                getSharedPreferences(ADB_KEY_PREFS, MODE_PRIVATE).edit()
                    .remove("adbkey")
                    .putBoolean("paired", false)
                    .commit()
                AdbKeyHolder.clear()
                serviceScope.launch {
                    if (pluginReady()) runCatching { AdbPluginManager.resetKey() }
                    beginPairingDiscovery()
                }
            }
            ACTION_REPLY -> {
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                val pairingState = prefs.getString("state", "idle")
                if (pairingInFlight || pairingState !in setOf("searching", "found")) {
                    Log.i("SaltfishAdbPairing", "Ignoring duplicate or stale pairing-code submission")
                    return START_NOT_STICKY
                }
                val code = (safeIntent.getStringExtra(EXTRA_CODE)
                    ?: RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT_CODE)?.toString()).orEmpty().trim()
                val host = safeIntent.getStringExtra(EXTRA_HOST).orEmpty().ifBlank { prefs.getString("found_host", "").orEmpty() }
                val port = safeIntent.getIntExtra(EXTRA_PORT, -1).takeIf { it > 0 } ?: prefs.getInt("found_port", -1)
                if (!code.matches(Regex("\\d{6}"))) {
                    finishWithFailure(getString(R.string.pairing_invalid_input))
                } else if (host.isBlank() || port <= 0) {
                    // Code captured before mDNS resolved the pairing port: queue
                    // it and submit exactly once when the endpoint appears.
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
        return START_STICKY
    }

    /** 先让服务进入前台（满足 startForegroundService 5 秒限制），再在 IO 线程查询插件密钥状态。 */
    private fun dispatchStartOrReconnect(isStart: Boolean) {
        runCatching { startAsForeground(workingNotification()) }
        serviceScope.launch {
            val paired = resolvePairedKey()
            mainHandler.post {
                if (isStart) {
                    if (paired) beginConnectOnce(forceWireless = true) else beginPairingDiscovery()
                } else {
                    if (isTcpMode() && !paired) beginConnectOnce(forceWireless = false)
                    else if (paired) beginConnectOnce(forceWireless = true)
                    else beginPairingDiscovery()
                }
            }
        }
    }

    /** 插件模式下以插件真实持久化的 key 为准，避免两套 paired 标记错位。 */
    private suspend fun resolvePairedKey(): Boolean {
        if (pluginReady()) {
            val pluginHasKey = runCatching {
                withContext(Dispatchers.IO) { AdbPluginManager.checkPairedBlocking(2_500L) }
            }.getOrNull()
            if (pluginHasKey != null) return pluginHasKey
        }
        return getSharedPreferences(ADB_KEY_PREFS, MODE_PRIVATE).getBoolean("paired", false)
    }

    private fun transport(): String = getSharedPreferences(PREFS, MODE_PRIVATE)
        .getString(KEY_TRANSPORT, TRANSPORT_WIRELESS) ?: TRANSPORT_WIRELESS

    private fun isTcpMode(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || transport() == TRANSPORT_TCP

    private fun isWirelessDebuggingEnabled(): Boolean = runCatching {
        Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)

    private fun startPairingMdns() {
        pairingMdns?.stop()
        pairingMdns = AdbMdns(this, AdbMdns.TLS_PAIRING, pairingObserver).also { it.start() }
    }

    private fun startConnectMdns() {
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

    private fun cancelJobs() {
        stopKeepAlive()
        pairingTimeoutJob?.cancel(); pairingTimeoutJob = null
        connectJob?.cancel(); connectJob = null
        portScanJob?.cancel(); portScanJob = null
        verifyingConnection = false
        pairingInFlight = false
    }

    private fun resetConnectState() {
        discoveredConnect = null
        scannedPorts = emptySet()
        lastEphemeralScanAt = 0L
        failedEndpoints.clear()
    }

    /** Step 1: discover the system pairing service and wait for the six-digit code. */
    private fun beginPairingDiscovery() {
        cancelJobs()
        stopMdns()
        AdbSessionManager.close()
        deactivateShellSession()
        resetConnectState()
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        prefs.edit()
            .putString("state", "searching").putString("result", "")
            .putString(KEY_TRANSPORT, TRANSPORT_WIRELESS)
            .putBoolean("auto_capture_active", true)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").remove("captured_pair_host").putInt("found_port", -1)
            .remove(KEY_PENDING_CODE).remove(KEY_CODE_CAPTURED_AT)
            .apply()
        startAsForeground(searchingNotification())
        startPairingMdns()
        // Shizuku/aShell You also listen for the connect service before pairing;
        // this gives us the connect port immediately after pairing succeeds.
        startConnectMdns()
        pairingTimeoutJob = serviceScope.launch {
            delay(PAIRING_DISCOVERY_TIMEOUT_MS)
            val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
            if (state == "searching" || state == "found") {
                finishWithFailure(getString(R.string.pairing_search_timeout))
            }
        }
    }

    private fun maybeSubmitPendingCode() {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val state = prefs.getString("state", "idle")
        if (pairingInFlight || state !in setOf("searching", "found")) return
        val code = prefs.getString(KEY_PENDING_CODE, null)?.trim().orEmpty()
        if (!code.matches(Regex("\\d{6}"))) return
        val host = prefs.getString("found_host", null).orEmpty().trim()
        val port = prefs.getInt("found_port", -1)
        if (host.isBlank() || port <= 0) return
        startPairing(host, port, code)
    }

    private fun startPairing(host: String, port: Int, code: String) {
        if (pairingInFlight) return
        pairingInFlight = true
        pairingTimeoutJob?.cancel(); pairingTimeoutJob = null
        pairingMdns?.stop(); pairingMdns = null // pairing side stops as soon as code submitted
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "working")
            .putString("result", "")
            .putString("found_host", host)
            .putInt("found_port", port)
            .putInt(KEY_LAST_PAIR_PORT, port)
            .putBoolean("auto_capture_submitted", true)
            .remove(KEY_PENDING_CODE)
            .remove(KEY_CODE_CAPTURED_AT)
            .apply()
        startAsForeground(workingNotification())
        serviceScope.launch {
            if (pluginReady()) {
                // 免调试激活也统一交给「咸鱼 ADB 服务插件」完成真实配对与连接，
                // 避免主应用进程断开/被覆盖后出现“给权限又自动撤销”。
                val pairResult = runCatching { AdbPluginManager.pairDevice("127.0.0.1", port, code) }.getOrNull()
                pairingInFlight = false
                if (pairResult?.ok == true) {
                    getSharedPreferences(ADB_KEY_PREFS, MODE_PRIVATE).edit().putBoolean("paired", true).commit()
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_TRANSPORT, TRANSPORT_WIRELESS)
                        .putString("state", "connecting")
                        .putString("result", getString(R.string.pairing_connecting))
                        .putBoolean("auto_capture_active", false)
                        .putBoolean("auto_capture_submitted", false)
                        .putBoolean(KEY_NEEDS_WIRELESS, false)
                        .apply()
                    startAsForeground(postPairingNotification())
                    startPluginConnectJob()
                } else {
                    finishWithFailure(pairResult?.message?.takeIf { it.isNotBlank() } ?: getString(R.string.pairing_failed))
                }
                return@launch
            }
            val key = AdbKeyHolder.get(
                PreferenceAdbKeyStore(getSharedPreferences(ADB_KEY_PREFS, MODE_PRIVATE)),
                "Saltfish Shell",
            )
            val result = runCatching { pairAtEndpoint(host, port, code, key) }
            result.exceptionOrNull()?.let {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
            pairingInFlight = false
            if (result.isSuccess && result.getOrDefault(false)) {
                getSharedPreferences(ADB_KEY_PREFS, MODE_PRIVATE).edit().putBoolean("paired", true).commit()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_TRANSPORT, TRANSPORT_WIRELESS)
                    .putString("state", "connecting")
                    .putString("result", getString(R.string.pairing_connecting))
                    .putBoolean("auto_capture_active", false)
                    .putBoolean("auto_capture_submitted", false)
                    .putBoolean(KEY_NEEDS_WIRELESS, false)
                    .apply()
                startAsForeground(postPairingNotification())
                failedEndpoints.clear()
                // Start a fresh connect discovery for the just-paired key.
                if (connectMdns == null) startConnectMdns()
                startSingleConnectJob(tcp = false, timeoutMs = CONNECT_ATTEMPT_TIMEOUT_MS)
            } else {
                val reason = result.exceptionOrNull()?.let { error ->
                    Log.w("SaltfishAdbPairing", "Pairing failed", error)
                    pairingFailureMessage(error)
                } ?: getString(R.string.pairing_failed)
                finishWithFailure(reason)
            }
        }
    }

    /** 免调试激活复用插件内的真实配对连接；优先 mDNS，其次插件检测，最后少量固定端口兜底。 */
    private fun startPluginConnectJob() {
        connectJob?.cancel()
        connectJob = serviceScope.launch {
            val candidates = LinkedHashSet<Pair<String, Int>>()
            // 1) 主应用 _adb-tls-connect._tcp 的 mDNS 结果优先（beginPairingDiscovery 已启动监听）。
            if (connectMdns == null) startConnectMdns()
            val mdnsDeadline = System.currentTimeMillis() + 3_500L
            while (System.currentTimeMillis() < mdnsDeadline) {
                discoveredConnect?.takeIf { it.second in 1..65535 }?.let {
                    candidates.add(it)
                    break
                }
                delay(120L)
            }
            // 2) 交给插件内部发现：常驻 mDNS + 系统端口 + lastPort + 真实 uid=2000 握手。
            val detect = runCatching { AdbPluginManager.detectSystemPort() }.getOrNull()
            if (detect?.ok == true) {
                val p = detect.json?.optInt("port", -1) ?: -1
                if (p in 1..65535) {
                    val h = detect.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
                    candidates.add(h to p)
                }
            }
            // 3) 有界兜底：仅少量常见端口，绝不调用 scanDynamicPorts(1, 30000)。
            if (candidates.isEmpty()) {
                val scan = runCatching {
                    AdbPluginManager.scanFixedPorts(
                        intArrayOf(5555, 5554, 37373, 42069),
                        concurrency = 8,
                        timeoutMs = 160,
                    )
                }.getOrNull()
                if (scan?.ok == true) {
                    val p = scan.json?.optInt("port", -1) ?: -1
                    if (p in 1..65535) {
                        val h = scan.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
                        candidates.add(h to p)
                    }
                }
            }
            if (candidates.isEmpty()) {
                finishWithFailure("连接失败：未找到可用 ADB 端口，请确认无线调试已开启后重试。")
                return@launch
            }
            var lastFailure: String? = null
            for ((host, port) in candidates) {
                if (!isActive) return@launch
                val result = runCatching { AdbPluginManager.connectDevice(host, port) }.getOrNull()
                if (result?.ok == true) {
                    // 缺失 uid 字段绝不允许默认成 2000；必须由插件真实返回并等于 2000。
                    val uid = result.json?.optInt("uid", -1) ?: -1
                    if (uid != 2000) {
                        lastFailure = "ADB Shell 权限校验失败：返回 UID $uid，需要 2000。"
                        continue
                    }
                    val model = result.json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
                    onVerified(uid, host, port, pluginSession = true, deviceModel = model)
                    return@launch
                }
                lastFailure = result?.message?.takeIf { it.isNotBlank() }
            }
            finishWithFailure(lastFailure ?: "ADB 握手失败，请重试或重新配对。")
        }
    }

    /** Tries 127.0.0.1 first (Shizuku) and falls back to the Wi-Fi IP from the system dialog. */
    private fun pairAtEndpoint(host: String, port: Int, code: String, key: AdbKey): Boolean {
        val first = runCatching { AdbPairingClient(host, port, code, key).use { it.start() } }
        if (first.isSuccess && first.getOrDefault(false)) return true
        val firstError = first.exceptionOrNull()
        val captured = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString("captured_pair_host", null)?.trim().orEmpty()
        if (host == "127.0.0.1" && captured.isNotBlank() && captured != host) {
            val second = runCatching { AdbPairingClient(captured, port, code, key).use { it.start() } }
            if (second.isSuccess && second.getOrDefault(false)) return true
            throw (second.exceptionOrNull() ?: firstError ?: IllegalStateException("Pairing rejected"))
        }
        throw (firstError ?: IllegalStateException("Pairing rejected"))
    }

    /** Step 2: connect once with the stored paired key; used after pairing and on manual reconnect. */
    private fun beginConnectOnce(forceWireless: Boolean = false) {
        cancelJobs()
        stopMdns()
        AdbSessionManager.close()
        deactivateShellSession()
        resetConnectState()
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!forceWireless && isTcpMode()) {
            val host = prefs.getString(KEY_TCP_HOST, null)?.trim().orEmpty().ifBlank { DEFAULT_TCP_HOST }
            val port = prefs.getInt(KEY_TCP_PORT, DEFAULT_TCP_PORT).let { if (it in 1..65535) it else DEFAULT_TCP_PORT }
            startTcpJob(host, port)
            return
        }
        // 部分 ROM 会把 adb_wifi_enabled 隐藏成 0；插件模式以插件内真实 mDNS/端口检测为准。
        if (!isWirelessDebuggingEnabled() && !pluginReady()) {
            finishWithFailure("无线调试未开启，请先打开系统“无线调试”再点连接。", needsWireless = true)
            return
        }
        prefs.edit()
            .putString(KEY_TRANSPORT, TRANSPORT_WIRELESS)
            .putString("state", "connecting")
            .putString("result", getString(R.string.pairing_connecting))
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").remove("captured_pair_host").putInt("found_port", -1)
            .apply()
        startAsForeground(postPairingNotification())
        startConnectMdns()
        startSingleConnectJob(tcp = false, timeoutMs = CONNECT_ATTEMPT_TIMEOUT_MS)
    }

    /** Android 10 / explicit TCP target: one-shot classic ADB connect. */
    private fun beginTcpConnect(host: String, port: Int) {
        cancelJobs()
        stopMdns()
        AdbSessionManager.close()
        deactivateShellSession()
        resetConnectState()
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
        startTcpJob(host, port)
    }

    private fun startTcpJob(host: String, port: Int) {
        discoveredConnect = host to port
        startAsForeground(workingNotification())
        startSingleConnectJob(tcp = true, timeoutMs = TCP_CONNECT_TIMEOUT_MS)
    }

    /**
     * Single bounded connect attempt (no background retry after it ends).
     * It uses the exact AdbKey instance kept by [AdbKeyHolder] and discovers
     * the local connect port without relying solely on mDNS.
     */
    private fun startSingleConnectJob(tcp: Boolean, timeoutMs: Long) {
        if (!tcp && pluginReady()) {
            startPluginConnectJob()
            return
        }
        connectJob?.cancel()
        val excludedPairPort = pairingPortToExclude()
        connectJob = serviceScope.launch {
            val startedAt = System.currentTimeMillis()
            var round = 0
            while (isActive) {
                val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                if (state == "connected") return@launch
                if (state != "connecting") return@launch
                if (System.currentTimeMillis() - startedAt >= timeoutMs) {
                    finishWithFailure("连接超时：请确认无线调试仍然开启，然后点“重试连接”。")
                    return@launch
                }
                if (!tcp && !pluginReady() && !isWirelessDebuggingEnabled()) {
                    finishWithFailure("无线调试已关闭，请重新打开后再点连接。", needsWireless = true)
                    return@launch
                }

                val now = System.currentTimeMillis()
                if (!tcp && (connectMdns == null || now - connectMdnsLastStart > 10_000L)) {
                    startConnectMdns()
                }
                if (!tcp && portScanJob?.isActive != true &&
                    now - lastEphemeralScanAt > 8_000L && now - startedAt > 900L
                ) {
                    lastEphemeralScanAt = now
                    portScanJob = serviceScope.launch {
                        val found = AdbLocalEndpointFinder.scanEphemeralPorts(excludePort = excludedPairPort)
                        scannedPorts = found.toSet()
                    }
                }

                val candidates = buildConnectCandidates(tcp, excludedPairPort)
                var openTried = 0
                for ((host, port) in candidates) {
                    if (!isActive) return@launch
                    if (System.currentTimeMillis() - startedAt >= timeoutMs) break
                    if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle") != "connecting") return@launch
                    if (!tcp && port == excludedPairPort) continue
                    if (!AdbLocalEndpointFinder.isPortOpen(host, port, 160)) continue
                    if (!tcp && isEndpointCoolingDown(host, port)) continue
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
                    Log.w("SaltfishAdbPairing", "ADB endpoint $host:$port rejected", result.exceptionOrNull())
                    if (!tcp) markEndpointFailed(host, port)
                }
                round++
                delay(if (round <= 1) 450L else 800L)
            }
        }
    }

    private fun pairingPortToExclude(): Int =
        getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_LAST_PAIR_PORT, -1)

    private fun buildConnectCandidates(tcp: Boolean, excluded: Int): List<Pair<String, Int>> {
        val list = LinkedHashSet<Pair<String, Int>>()
        if (tcp) {
            discoveredConnect?.let { list.add(it) }
            val host = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_TCP_HOST, null)?.trim().orEmpty().ifBlank { DEFAULT_TCP_HOST }
            val port = getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_TCP_PORT, DEFAULT_TCP_PORT).let { if (it in 1..65535) it else DEFAULT_TCP_PORT }
            list.add(host to port)
            return list.toList()
        }
        fun addPort(port: Int) {
            if (port in 1..65535 && port != excluded) list.add("127.0.0.1" to port)
        }
        discoveredConnect?.takeIf { it.second > 0 && it.second != excluded }?.let { list.add(it) }
        AdbLocalEndpointFinder.systemReportedPorts(this).forEach(::addPort)
        AdbLocalEndpointFinder.procfsListeningPorts().forEach(::addPort)
        scannedPorts.forEach(::addPort)
        COMMON_LOCAL_ADB_PORTS.forEach(::addPort)
        return list.toList()
    }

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

    private fun connectAndVerify(host: String, port: Int): Int {
        val keyPrefs = getSharedPreferences(ADB_KEY_PREFS, MODE_PRIVATE)
        // Same cached instance used by pairing — never regenerates a different key.
        val key = AdbKeyHolder.get(PreferenceAdbKeyStore(keyPrefs), "Saltfish Shell")
        val client = AdbClient(host, port, key)
        try {
            client.connect()
            val output = StringBuilder()
            client.shellCommand("id -u", readTimeoutMs = 4_000) { bytes -> output.append(String(bytes, Charsets.UTF_8)) }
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

    private fun onVerified(
        uid: Int,
        host: String,
        port: Int,
        pluginSession: Boolean = false,
        deviceModel: String = "",
    ) {
        if (pluginSession) {
            if (!AdbPluginManager.ensureBoundSync(9_000L)) {
                finishWithFailure("插件绑定失败，无法保持 ADB 会话。")
                return
            }
            val probe = AdbPluginManager.executeBlocking("id", 9_000L)
            val realUid = Regex("uid=(\\d+)")
                .find(probe.json?.optString("stdout").orEmpty())
                ?.groupValues?.get(1)?.toIntOrNull()
            if (!probe.ok || realUid != 2000) {
                finishWithFailure("ADB Shell 校验失败：未取得 uid=2000。")
                return
            }
            runCatching { AdbSessionManager.installPluginSession() }
        }
        val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        val wasActive = activationPrefs.getBoolean("activated", false) && AdbSessionManager.isConnected()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .remove(KEY_LAST_PAIR_PORT)
            .remove("found_host").remove("captured_pair_host")
            .putInt("found_port", port)
            .apply()
        val bootCount = runCatching {
            Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        activationPrefs.edit()
            .putBoolean("activated", true)
            .putString("backend", "adb_shell")
            .putInt("shell_uid", uid)
            .putBoolean("plugin_session", pluginSession)
            .putString("last_device_model", deviceModel)
            .apply()
        ShellUptime.start(activationPrefs, bootCount)
        if (!wasActive) {
            mainHandler.post {
                Toast.makeText(applicationContext, "已成功获取权限", Toast.LENGTH_SHORT).show()
            }
        }
        presentingStopDiscovery()
        PairingCodeAccessibilityService.setCaptureActive(this, false)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "connected")
            .putString("result", getString(R.string.activation_connected))
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .apply()
        startAsForeground(connectedNotification(getString(R.string.activation_connected)))
        startKeepAlive()
        connectJob = null
        portScanJob?.cancel(); portScanJob = null
        // 免调试/无线激活成功后立即稳固权限，避免 OEM 权限监控在给目标应用授权时撤销。
        serviceScope.launch { stabilizeAfterActivation() }
    }

    /**
     * 关闭厂商“权限监控”并把主应用、插件加入省电白名单。很多 ROM（含真我/OPPO/小米）
     * 会在检测到 ADB 授权后自动收回刚授予的权限，这一步必须在连接成功后真实执行。
     */
    private suspend fun stabilizeAfterActivation() {
        if (!AdbSessionManager.isConnected()) return
        val commands = listOf(
            "cmd deviceidle whitelist +com.sukisu.nova",
            "cmd deviceidle whitelist +com.sukisu.nova.adbplugin",
            "am set-standby-bucket com.sukisu.nova active",
            "am set-standby-bucket com.sukisu.nova.adbplugin active",
            "cmd appops set com.sukisu.nova RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set com.sukisu.nova.adbplugin RUN_ANY_IN_BACKGROUND allow",
        )
        for (command in commands) {
            runCatching { AdbSessionManager.execute("$command 2>&1") }
        }
        // 仅做诊断记录，不阻塞激活；用于定位 OEM 后台清理（o-kill）。
        runCatching {
            val exitInfo = AdbSessionManager.execute("dumpsys activity exit-info com.sukisu.nova.adbplugin 2>&1")
            Log.i("SaltfishStabilize", "plugin exit-info: ${exitInfo.take(800)}")
        }
    }

    /**
     * Keeps the established ADB transport observable until the user explicitly
     * disconnects. The echo probe is skipped while the CPU-heavy permission scan
     * runs, so a busy scanner can no longer produce a false keepalive timeout and
     * tear down a healthy session. A real timeout inside ping() still drops the
     * (now desynchronised) socket so the UI never reports a dead transport as active.
     */
    private fun startKeepAlive() {
        if (keepAliveJob?.isActive == true) return
        keepAliveJob = serviceScope.launch {
            while (isActive) {
                delay(20_000L)
                if (!AdbSessionManager.isConnected() || AdbSessionManager.isRootBackend()) break
                if (ShellTargetScanner.isScanning || ShellPermissionManager.isListing || ShellPermissionManager.isMutating) continue
                val alive = runCatching { AdbSessionManager.ping() }.getOrDefault(true)
                if (!alive) {
                    Log.w("SaltfishAdbPairing", "ADB keepalive stopped: transport is gone")
                    break
                }
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    private fun presentingStopDiscovery() {
        pairingMdns?.stop()
        connectMdns?.stop()
        pairingMdns = null
        connectMdns = null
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

    private fun finishWithFailure(message: String, needsWireless: Boolean = false) {
        val keepCapture = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getBoolean("auto_capture_active", false) && !needsWireless
        cancelJobs()
        stopMdns()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "failed")
            .putString("result", message)
            .putBoolean("auto_capture_active", keepCapture)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, needsWireless)
            .apply()
        if (keepCapture) PairingCodeAccessibilityService.setCaptureActive(this, true)
        stopForeground(STOP_FOREGROUND_REMOVE)
        runCatching {
            getSystemService(NotificationManager::class.java).notify(
                NOTIFICATION_ID,
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_saltfish)
                    .setContentTitle(getString(R.string.pairing_result_title))
                    .setContentText(message)
                    .setAutoCancel(true)
                    .build(),
            )
        }
        stopSelf()
    }

    private fun disconnectEverything() {
        cancelJobs()
        AdbSessionManager.close()
        stopMdns()
        deactivateShellSession()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "idle").putString("result", "")
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove(KEY_PENDING_CODE).remove(KEY_CODE_CAPTURED_AT)
            .remove("found_host").remove("captured_pair_host").putInt("found_port", -1).apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun deactivateShellSession() {
        val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        ShellUptime.reset(activationPrefs)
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

    private fun postPairingNotification(): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_saltfish)
            .setContentTitle(getString(R.string.pairing_post_pair_title))
            .setContentText(getString(R.string.pairing_post_pair_text))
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

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        codePrefsListener?.let { listener ->
            runCatching {
                getSharedPreferences(PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(listener)
            }
        }
        codePrefsListener = null
        pairingMdns?.stop()
        connectMdns?.stop()
        pairingMdns = null
        connectMdns = null
        stopKeepAlive()
        // Do not tear down an established ADB Shell session here; only an
        // explicit disconnect or a new activation attempt may drop it.
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}