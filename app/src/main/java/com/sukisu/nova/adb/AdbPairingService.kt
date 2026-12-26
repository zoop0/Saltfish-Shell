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
import android.os.IBinder
import android.os.SystemClock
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AdbPairingService : Service() {
    companion object {
        const val ACTION_START = "com.sukisu.nova.adb.START_PAIRING"
        private const val ACTION_RECONNECT = "com.sukisu.nova.adb.RECONNECT_PAIRING"
        private const val ACTION_REPLY = "com.sukisu.nova.adb.REPLY_PAIRING"
        private const val ACTION_DISCONNECT = "com.sukisu.nova.adb.DISCONNECT"
        private const val ACTION_REPAIR = "com.sukisu.nova.adb.REPAIR_PAIRING"
        const val SAVED_PREFS = "saltfish_adb_saved"
        const val KEY_NEEDS_WIRELESS = "needs_wireless"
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
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
    private var pairingTimeoutJob: Job? = null
    private var connectTimeoutJob: Job? = null
    private var watchdogJob: Job? = null
    private var reconnectJob: Job? = null
    private var verifyingConnection = false
    private val observer = Observer<AdbMdns.ServiceEndpoint> { endpoint ->
        val port = endpoint.port
        when {
            port > 0 -> {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("found_host", endpoint.host).putInt("found_port", port).putString("state", "found").apply()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, inputNotification(endpoint))
            }
            port == -2 -> finishWithMessage(getString(R.string.pairing_discovery_failed))
            port == -1 -> {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .remove("found_host").putInt("found_port", -1).putString("state", "searching").apply()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, searchingNotification())
            }
        }
    }

    private val connectObserver = Observer<AdbMdns.ServiceEndpoint> { endpoint ->
        val port = endpoint.port
        when {
            port > 0 && !verifyingConnection -> {
                verifyingConnection = true
                connectMdns?.stop()
                connectMdns = null
                serviceScope.launch { verifyAdbShellConnection(endpoint) }
            }
            port == -2 -> {
                // A silent direct-connect probe during a manual pairing attempt
                // must not abort pairing discovery.
                if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle") == "connecting") {
                    finishWithMessage(getString(R.string.pairing_connect_failed))
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.pairing_notification_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setShowBadge(false)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            null -> {
                // START_STICKY may restart this foreground service with a null intent
                // after Android reclaims the process while the user is in Settings.
                // Rebuild the discovery state instead of silently abandoning pairing.
                when (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")) {
                    "searching" -> {
                        startAsForeground(searchingNotification())
                        if (mdns == null) {
                            mdns = AdbMdns(this, AdbMdns.TLS_PAIRING, observer).also { it.start() }
                        }
                        serviceScope.launch {
                            kotlinx.coroutines.delay(120_000)
                            if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle") == "searching") {
                                mdns?.stop()
                                finishWithMessage(getString(R.string.pairing_search_timeout))
                            }
                        }
                    }
                    "found" -> {
                        val host = getSharedPreferences(PREFS, MODE_PRIVATE).getString("found_host", "").orEmpty()
                        val port = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("found_port", -1)
                        if (host.isNotBlank() && port > 0) {
                            startAsForeground(inputNotification(AdbMdns.ServiceEndpoint(host, port)))
                        } else {
                            finishWithMessage(getString(R.string.pairing_discovery_failed))
                        }
                    }
                    "working", "connecting" -> {
                        // The in-flight TLS coroutine cannot be reconstructed after process death.
                        finishWithMessage(getString(R.string.pairing_connect_failed))
                    }
                    "connected" -> {
                        // Process was reclaimed while the foreground service was alive: rebuild
                        // the TCP session from the single saved endpoint.
                        startAsForeground(workingNotification())
                        beginReconnect()
                    }
                    else -> return START_NOT_STICKY
                }
            }
            ACTION_DISCONNECT -> {
                verifyingConnection = false
                cancelConnectionJobs()
                AdbSessionManager.close()
                mdns?.stop()
                connectMdns?.stop()
                mdns = null
                connectMdns = null
                deactivateShellSession()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("state", "idle").putString("result", "")
                    .putBoolean("auto_capture_active", false)
                    .putBoolean("auto_capture_submitted", false)
                    .remove("found_host").putInt("found_port", -1).apply()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, ACTION_RECONNECT -> {
                val isReconnect = intent.action == ACTION_RECONNECT
                try {
                    if (isReconnect || hasPairedKey()) {
                        // Reuse the single saved connection / already-paired key first.
                        // Never start a new system pairing on every click: that was what
                        // piled up duplicate "Saltfish" entries in Wireless debugging.
                        beginReconnect()
                    } else {
                        beginPairingDiscovery(tryDirectConnect = false)
                    }
                } catch (error: Throwable) {
                    Log.e("SaltfishAdbPairing", "Unable to start wireless pairing", error)
                    finishWithMessage(getString(R.string.pairing_discovery_failed))
                }
            }
            ACTION_REPAIR -> {
                // Only an explicit "重新配对" starts a fresh pairing-code exchange.
                verifyingConnection = false
                cancelConnectionJobs()
                getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE).edit().putBoolean("paired", false).apply()
                getSharedPreferences(SAVED_PREFS, MODE_PRIVATE).edit().clear().apply()
                beginPairingDiscovery(tryDirectConnect = false)
            }
            ACTION_REPLY -> {
                // The notification RemoteInput and accessibility auto-capture can
                // race. Accept exactly one code for each discovered pairing endpoint.
                val pairingState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                if (pairingState !in setOf("searching", "found")) {
                    Log.i("SaltfishAdbPairing", "Ignoring duplicate or stale pairing-code submission")
                    return START_NOT_STICKY
                }
                val code = (intent.getStringExtra(EXTRA_CODE)
                    ?: RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT_CODE)?.toString()).orEmpty().trim()
                val host = intent.getStringExtra(EXTRA_HOST).orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, -1)
                mdns?.stop()
                mdns = null
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("state", "working")
                    .putString("found_host", host)
                    .putInt("found_port", port)
                    .apply()
                val notification = workingNotification()
                startAsForeground(notification)
                if (!code.matches(Regex("\\d{6}")) || host.isBlank() || port <= 0) {
                    finishWithMessage(getString(R.string.pairing_invalid_input))
                } else {
                    serviceScope.launch {
                        val result = runCatching {
                            val keyPrefs = getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE)
                            val key = AdbKey(PreferenceAdbKeyStore(keyPrefs), "Saltfish Shell")
                            AdbPairingClient(host, port, code, key).use { it.start() }
                        }
                        result.exceptionOrNull()?.let {
                            if (it is kotlinx.coroutines.CancellationException) throw it
                        }
                        if (result.isSuccess && result.getOrDefault(false)) {
                            // The key is now registered with the system adbd. Record it
                            // so future starts can skip pairing and reconnect directly.
                            getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE).edit().putBoolean("paired", true).apply()
                            mdns?.stop()
                            mdns = null
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                                .putString("state", "connecting")
                                .putString("result", getString(R.string.pairing_connecting)).apply()
                            startAsForeground(workingNotification())
                            pairingTimeoutJob?.cancel()
                            startAdbConnectDiscovery()
                        } else {
                            val reason = result.exceptionOrNull()?.let { error ->
                                Log.w("SaltfishAdbPairing", "Pairing failed", error)
                                when (error) {
                                    is AdbInvalidPairingCodeException -> getString(R.string.pairing_wrong_code)
                                    else -> getString(
                                        R.string.pairing_failed_detail,
                                        error.message?.take(120)?.ifBlank { error.javaClass.simpleName }
                                            ?: error.javaClass.simpleName,
                                    )
                                }
                            } ?: getString(R.string.pairing_failed)
                            finishWithMessage(reason)
                        }
                    }
                }
            }
            else -> return START_NOT_STICKY
        }
        val currentState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
        return if (currentState in setOf("searching", "found", "working", "connecting", "connected")) {
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    /**
     * Full pairing flow: reset activation, discover the pairing endpoint and wait
     * for the user's pairing code. Used on first activation and when the user
     * explicitly chooses to re-pair after a failed reconnect.
     */
    private fun beginPairingDiscovery(tryDirectConnect: Boolean = false) {
        verifyingConnection = false
        cancelConnectionJobs()
        AdbSessionManager.close()
        mdns?.stop(); mdns = null
        connectMdns?.stop(); connectMdns = null
        deactivateShellSession()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "searching").putString("result", "")
            .putBoolean("auto_capture_active", true)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").putInt("found_port", -1).apply()
        startAsForeground(searchingNotification())
        if (mdns == null) {
            mdns = AdbMdns(this, AdbMdns.TLS_PAIRING, observer).also { it.start() }
        }
        if (tryDirectConnect) {
            // Silent probe: failures are ignored while pairing discovery stays alive.
            startAdbConnectDiscovery()
        }
        pairingTimeoutJob?.cancel()
        pairingTimeoutJob = serviceScope.launch {
            kotlinx.coroutines.delay(120_000)
            val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
            if (state == "searching") {
                mdns?.stop()
                finishWithMessage(getString(R.string.pairing_search_timeout))
            }
        }
    }

    private fun hasPairedKey(): Boolean {
        return getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE).getBoolean("paired", false)
    }

    private fun isWirelessDebuggingEnabled(): Boolean = runCatching {
        Settings.Global.getInt(contentResolver, "adb_wifi_enabled", 0) == 1
    }.getOrDefault(false)

    /** Only one saved endpoint is kept; a new successful connection overwrites it. */
    private fun savedEndpoint(): Pair<String, Int>? {
        val prefs = getSharedPreferences(SAVED_PREFS, MODE_PRIVATE)
        val host = prefs.getString("host", null)?.takeIf { it.isNotBlank() } ?: return null
        val port = prefs.getInt("port", -1)
        return if (port in 1..65535) host to port else null
    }

    private fun saveEndpoint(host: String, port: Int) {
        getSharedPreferences(SAVED_PREFS, MODE_PRIVATE).edit()
            .putString("host", host)
            .putInt("port", port)
            .putString("name", "${Build.MODEL.ifBlank { "Android" }} · 已保存连接")
            .putLong("saved_at", System.currentTimeMillis())
            .commit()
    }

    private fun cancelConnectionJobs() {
        pairingTimeoutJob?.cancel()
        connectTimeoutJob?.cancel()
        watchdogJob?.cancel()
        watchdogJob = null
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun beginReconnect() {
        verifyingConnection = false
        cancelConnectionJobs()
        mdns?.stop(); mdns = null
        connectMdns?.stop(); connectMdns = null
        AdbSessionManager.close()
        deactivateShellSession()
        if (!isWirelessDebuggingEnabled()) {
            finishWithMessage("无线调试未打开，请先打开系统“无线调试”后重试。", needsWireless = true)
            return
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "connecting").putString("result", "")
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .remove("found_host").putInt("found_port", -1).apply()
        startAsForeground(workingNotification())
        val saved = savedEndpoint()
        if (saved != null) {
            reconnectJob = serviceScope.launch {
                val direct = runCatching { connectAndVerify(saved.first, saved.second) }.getOrNull()
                if (direct == 2000) {
                    onVerified(2000, saved.first, saved.second)
                    return@launch
                }
                // The saved port may change after toggling Wireless debugging; fall back to mDNS.
                if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "") == "connecting") {
                    startAdbConnectDiscovery()
                }
            }
        } else {
            startAdbConnectDiscovery()
        }
    }

    private fun startAdbConnectDiscovery() {
        connectTimeoutJob?.cancel()
        connectMdns?.stop()
        connectMdns = AdbMdns(this, AdbMdns.TLS_CONNECT, connectObserver).also { it.start() }
        connectTimeoutJob = serviceScope.launch {
            kotlinx.coroutines.delay(45_000)
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "") == "connecting") {
                connectMdns?.stop()
                connectMdns = null
                val wirelessOff = !isWirelessDebuggingEnabled()
                finishWithMessage(
                    if (wirelessOff) "无线调试未打开，请先打开系统“无线调试”后重试。"
                    else getString(R.string.pairing_connect_failed),
                    needsWireless = wirelessOff,
                )
            }
        }
    }

    private suspend fun connectAndVerify(host: String, port: Int): Int {
        val keyPrefs = getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE)
        val key = AdbKey(PreferenceAdbKeyStore(keyPrefs), "Saltfish Shell")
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

    private suspend fun verifyAdbShellConnection(endpoint: AdbMdns.ServiceEndpoint) {
        val result = runCatching { connectAndVerify(endpoint.host, endpoint.port) }
        result.exceptionOrNull()?.let {
            if (it is kotlinx.coroutines.CancellationException) throw it
        }
        val uid = result.getOrNull()
        verifyingConnection = false
        if (result.isSuccess && uid == 2000) {
            onVerified(uid, endpoint.host, endpoint.port)
        } else {
            result.exceptionOrNull()?.let { Log.w("SaltfishAdbPairing", "ADB Shell verification failed", it) }
            // When this was a silent direct-connect probe during manual pairing,
            // keep waiting for the pairing-code exchange instead of failing.
            val currentState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
            if (currentState in setOf("searching", "found")) return
            val wirelessOff = !isWirelessDebuggingEnabled()
            finishWithMessage(
                if (wirelessOff) "无线调试未打开，请先打开系统“无线调试”后重试。"
                else if (uid != null) getString(R.string.pairing_unexpected_uid, uid)
                else getString(R.string.pairing_connect_failed),
                needsWireless = wirelessOff,
            )
        }
    }

    private fun onVerified(uid: Int, host: String, port: Int) {
        saveEndpoint(host, port)
        val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
        val bootCount = currentBootCount()
        activationPrefs.edit()
            .putBoolean("activated", true)
            .putString("backend", "adb_shell")
            .putInt("shell_uid", uid)
            .apply()
        // Reconnecting continues the counter instead of restarting it.
        ShellUptime.start(activationPrefs, bootCount)
        // Runs for every activation method and confirms with a bottom toast.
        ShellPostActivation.runAsync(this)
        finishWithMessage(getString(R.string.activation_connected), success = true)
        startConnectionWatchdog()
    }

    /** Keeps the wireless ADB session alive and transparently reconnects after idle drops. */
    private fun startConnectionWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(8_000L)
                val currentState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                if (currentState != "connected") return@launch
                if (AdbSessionManager.isConnected() && AdbSessionManager.ping()) continue
                Log.i("SaltfishAdbPairing", "ADB session dropped; starting automatic reconnect")
                AdbSessionManager.close()
                deactivateShellSession()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("state", "connecting")
                    .putString("result", "连接已断开，正在后台自动重连…")
                    .putBoolean(KEY_NEEDS_WIRELESS, false)
                    .apply()
                startAsForeground(workingNotification())
                if (!isWirelessDebuggingEnabled()) {
                    finishWithMessage("无线调试未打开，请先打开系统“无线调试”后重试。", needsWireless = true)
                    return@launch
                }
                val saved = savedEndpoint()
                var reconnected = false
                if (saved != null) {
                    val result = withTimeoutOrNull(16_000L) {
                        runCatching { connectAndVerify(saved.first, saved.second) }.getOrNull()
                    }
                    if (result == 2000) {
                        onVerified(2000, saved.first, saved.second)
                        reconnected = true
                    }
                }
                if (!reconnected) {
                    startAdbConnectDiscovery()
                }
                return@launch
            }
        }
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
            .setSmallIcon(android.R.drawable.stat_sys_download)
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
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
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
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.pairing_working_title))
            .setContentText(getString(R.string.pairing_working_text))
            .setOngoing(true)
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
        connectTimeoutJob?.cancel()
        if (success) {
            mdns?.stop()
            connectMdns?.stop()
            mdns = null
            connectMdns = null
            startAsForeground(
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(getString(R.string.activation_connected))
                    .setContentText(message)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setContentIntent(openAppPendingIntent())
                    .build(),
            )
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java).notify(
                NOTIFICATION_ID,
                Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle(getString(R.string.pairing_result_title))
                    .setContentText(message)
                    .setAutoCancel(true)
                    .build(),
            )
            stopSelf()
        }
    }

    override fun onDestroy() {
        mdns?.stop()
        connectMdns?.stop()
        mdns = null
        connectMdns = null
// Do not tear down an established ADB Shell session here. The service may
        // be recreated by the system while the verified session in AdbSessionManager
        // is still alive; only an explicit disconnect should drop it.
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

}
