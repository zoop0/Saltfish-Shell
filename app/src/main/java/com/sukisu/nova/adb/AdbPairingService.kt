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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class AdbPairingService : Service() {
    companion object {
        const val ACTION_START = "com.sukisu.nova.adb.START_PAIRING"
        private const val ACTION_RECONNECT = "com.sukisu.nova.adb.RECONNECT_PAIRING"
        private const val ACTION_REPLY = "com.sukisu.nova.adb.REPLY_PAIRING"
        private const val ACTION_DISCONNECT = "com.sukisu.nova.adb.DISCONNECT"
        private const val EXTRA_PORT = "pairing_port"
        private const val EXTRA_CODE = "pairing_code_extra"
        private const val EXTRA_HOST = "pairing_host_extra"
        const val PREFS = "saltfish_pairing_state"
        fun replyIntent(context: Context, host: String, port: Int, code: String) = Intent(context, AdbPairingService::class.java)
            .setAction(ACTION_REPLY).putExtra(EXTRA_HOST, host).putExtra(EXTRA_PORT, port).putExtra(EXTRA_CODE, code)
        private const val INPUT_CODE = "pairing_code"
        private const val CHANNEL = "saltfish_adb_pairing_v2"
        private const val NOTIFICATION_ID = 721
        private const val MAX_AUTO_RECONNECTS = 3
        private const val AUTO_RECONNECT_WINDOW_MS = 120_000L
        fun startIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_START)
        fun reconnectIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_RECONNECT)
        fun disconnectIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_DISCONNECT)
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
    private var pairingTimeoutJob: Job? = null
    private var connectTimeoutJob: Job? = null
    private var heartbeatJob: Job? = null
    private var verifyingConnection = false
    private var sessionActivatedAt = 0L
    private var autoReconnectAttempts = 0
    private var autoReconnectWindowStart = 0L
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
                    else -> return START_NOT_STICKY
                }
            }
            ACTION_DISCONNECT -> {
                stopConnectionHeartbeat()
                verifyingConnection = false
                autoReconnectAttempts = 0
                autoReconnectWindowStart = 0L
                sessionActivatedAt = 0L
                pairingTimeoutJob?.cancel()
                connectTimeoutJob?.cancel()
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
                // Never tear down a verified live Shell session just because an activation
                // intent was fired again (duplicate taps, accessibility replay, etc.).
                if (ShellActivation.isActive(this)) {
                    finishWithMessage(getString(R.string.activation_connected), success = true)
                    return START_NOT_STICKY
                }
                stopConnectionHeartbeat()
                val isReconnect = intent.action == ACTION_RECONNECT
                if (!isReconnect) {
                    autoReconnectAttempts = 0
                    autoReconnectWindowStart = 0L
                    sessionActivatedAt = 0L
                }
                try {
                    if (isReconnect && hasPairedKey()) {
                        // Boot/automatic restore: reuse the persisted, already-paired ADB key.
                        verifyingConnection = false
                        AdbSessionManager.close()
                        mdns?.stop(); mdns = null
                        connectMdns?.stop(); connectMdns = null
                        deactivateShellSession()
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString("state", "connecting").putString("result", "")
                            .putBoolean("auto_capture_active", false)
                            .putBoolean("auto_capture_submitted", false)
                            .remove("found_host").putInt("found_port", -1).apply()
                        startAsForeground(workingNotification())
                        startAdbConnectDiscovery()
                    } else {
                        // Manual activation always starts pairing discovery. If a paired
                        // key exists we also probe the direct connect endpoint silently,
                        // so users who are still paired connect immediately while
                        // everyone else gets the pairing-code dialog instead of a
                        // 60-second failed reconnect.
                        beginPairingDiscovery(tryDirectConnect = hasPairedKey())
                    }
                } catch (error: Throwable) {
                    Log.e("SaltfishAdbPairing", "Unable to start wireless pairing", error)
                    finishWithMessage(getString(R.string.pairing_discovery_failed))
                }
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
        return if (currentState in setOf("searching", "found", "working", "connecting")) {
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
        stopConnectionHeartbeat()
        verifyingConnection = false
        AdbSessionManager.close()
        mdns?.stop(); mdns = null
        connectMdns?.stop(); connectMdns = null
        deactivateShellSession()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "searching").putString("result", "")
            .putBoolean("auto_capture_active", true)
            .putBoolean("auto_capture_submitted", false)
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

    private fun startAdbConnectDiscovery() {
        connectTimeoutJob?.cancel()
        connectMdns?.stop()
        connectMdns = AdbMdns(this, AdbMdns.TLS_CONNECT, connectObserver).also { it.start() }
        connectTimeoutJob = serviceScope.launch {
            kotlinx.coroutines.delay(60_000)
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "") == "connecting") {
                connectMdns?.stop()
                connectMdns = null
                // Keep the paired-key marker intact so the activation screen can
                // offer "open wireless debugging and retry" without re-pairing.
                finishWithMessage(getString(R.string.pairing_connect_failed))
            }
        }
    }

    private suspend fun verifyAdbShellConnection(endpoint: AdbMdns.ServiceEndpoint) {
        val result = runCatching {
            val keyPrefs = getSharedPreferences("saltfish_adb_keys", MODE_PRIVATE)
            val key = AdbKey(PreferenceAdbKeyStore(keyPrefs), "Saltfish Shell")
            val client = AdbClient(endpoint.host, endpoint.port, key)
            try {
                client.connect()
                val output = StringBuilder()
                client.shellCommand("id -u") { bytes -> output.append(String(bytes, Charsets.UTF_8)) }
                val uid = output.toString().trim().toIntOrNull()
                    ?: error("ADB Shell did not return a valid UID")
                check(uid == 2000) { getString(R.string.pairing_unexpected_uid, uid) }
                AdbSessionManager.install(client)
                uid
            } catch (error: Throwable) {
                client.close()
                throw error
            }
        }
        result.exceptionOrNull()?.let {
            if (it is kotlinx.coroutines.CancellationException) throw it
        }
        val uid = result.getOrNull()
        verifyingConnection = false
        if (result.isSuccess && uid == 2000) {
            val activationPrefs = getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE)
            val bootCount = currentBootCount()
            activationPrefs.edit()
                .putBoolean("activated", true)
                .putString("backend", "adb_shell")
                .putInt("shell_uid", uid)
                .apply()
            // Reconnecting continues the counter instead of restarting it.
            ShellUptime.start(activationPrefs, bootCount)
            sessionActivatedAt = SystemClock.elapsedRealtime()
            startConnectionHeartbeat()
            finishWithMessage(getString(R.string.activation_connected), success = true)
        } else {
            result.exceptionOrNull()?.let { Log.w("SaltfishAdbPairing", "ADB Shell verification failed", it) }
            // When this was a silent direct-connect probe during manual pairing,
            // keep waiting for the pairing-code exchange instead of failing.
            val currentState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
            if (currentState in setOf("searching", "found")) return
            finishWithMessage(
                if (uid != null) getString(R.string.pairing_unexpected_uid, uid)
                else getString(R.string.pairing_connect_failed),
            )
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

    private fun startConnectionHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                delay(10_000)
                if (!AdbSessionManager.isConnected()) continue
                if (!AdbSessionManager.ping()) {
                    handleConnectionLost()
                    break
                }
            }
        }
    }

    private fun stopConnectionHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /**
     * The idle health probe found a dead transport. Pause the uptime counter at
     * the detected disconnect, then try to restore the paired connection instead
     * of leaving the UI claiming a live session.
     */
    private fun handleConnectionLost() {
        stopConnectionHeartbeat()
        AdbSessionManager.close()
        deactivateShellSession()
        mdns?.stop(); mdns = null
        connectMdns?.stop(); connectMdns = null
        pairingTimeoutJob?.cancel()
        connectTimeoutJob?.cancel()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", "idle").putString("result", "")
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_capture_submitted", false)
            .remove("found_host").putInt("found_port", -1).apply()
        // Prevent an endless activate -> health-check fails -> activate loop on ROMs
        // that drop idle ADB transports quickly. A stable session resets the budget;
        // repeated failures inside a short window fall back to a manual retry.
        val now = SystemClock.elapsedRealtime()
        if (now - sessionActivatedAt >= 60_000L) autoReconnectAttempts = 0
        if (autoReconnectAttempts == 0) autoReconnectWindowStart = now
        autoReconnectAttempts++
        val flapping = autoReconnectAttempts > MAX_AUTO_RECONNECTS &&
            now - autoReconnectWindowStart < AUTO_RECONNECT_WINDOW_MS
        if (hasPairedKey() && !flapping) {
            // Reuse the normal reconnect path, which rediscovers the current port.
            runCatching {
                ContextCompat.startForegroundService(this, reconnectIntent(this))
            }.onFailure {
                finishWithMessage(getString(R.string.pairing_connect_failed))
            }
        } else if (flapping) {
            finishWithMessage("连接不稳定，已停止自动重新激活，请检查无线调试后手动重试。")
        } else {
            finishWithMessage(getString(R.string.pairing_connect_failed))
        }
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

    private fun finishWithMessage(message: String, success: Boolean = false) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString("state", if (success) "connected" else "failed")
            .putString("result", message)
            .putBoolean("auto_capture_active", false)
            .putBoolean("auto_start_pending", false)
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
        stopConnectionHeartbeat()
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
