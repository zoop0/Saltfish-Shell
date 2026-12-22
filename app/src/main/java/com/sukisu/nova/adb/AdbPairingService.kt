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
import androidx.lifecycle.Observer
import com.sukisu.nova.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AdbPairingService : Service() {
    companion object {
        const val ACTION_START = "com.sukisu.nova.adb.START_PAIRING"
        const val ACTION_RECONNECT = "com.sukisu.nova.adb.RECONNECT"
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
        fun startIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_START)
        fun disconnectIntent(context: Context) = Intent(context, AdbPairingService::class.java).setAction(ACTION_DISCONNECT)
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var mdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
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

    private fun startConnectionHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                delay(10_000)
                if (AdbSessionManager.isConnected()) {
                    AdbSessionManager.ping()
                }
            }
        }
    }

    private fun stopConnectionHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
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
            port == -2 -> finishWithMessage(getString(R.string.pairing_connect_failed))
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
                    "working", "connecting", "connected" -> {
                        // A process restart means the old socket is gone. Discard any
                        // uncheckpointed runtime before reconnecting the saved ADB identity.
                        ShellRuntimeTracker.stop(this)
                        startAsForeground(workingNotification())
                        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                            .putString("state", "connecting").apply()
                        startAdbConnectDiscovery()
                    }
                    else -> return START_NOT_STICKY
                }
            }
            ACTION_RECONNECT -> {
                // Reuse the saved wireless-debugging pairing identity; no pairing code is needed again.
                if (AdbSessionManager.isConnected()) return START_STICKY
                val savedState = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                val hasSavedAdbIdentity = getSharedPreferences("saltfish_activation", MODE_PRIVATE)
                    .getString("backend", null) == "adb_shell" ||
                    getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("paired", false)
                if (savedState !in setOf("connected", "connecting") && !hasSavedAdbIdentity) return START_NOT_STICKY
                verifyingConnection = false
                ShellRuntimeTracker.stop(this)
                mdns?.stop()
                connectMdns?.stop()
                mdns = null
                connectMdns = null
                startAsForeground(workingNotification())
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("state", "connecting").apply()
                startAdbConnectDiscovery()
                return START_STICKY
            }
            ACTION_DISCONNECT -> {
                stopConnectionHeartbeat()
                verifyingConnection = false
                ShellMonitorEventBus.publish("连接", "ADB Shell 已断开")
                ShellRuntimeTracker.stop(this)
                AdbSessionManager.close()
                mdns?.stop()
                connectMdns?.stop()
                mdns = null
                connectMdns = null
                getSharedPreferences("saltfish_activation", MODE_PRIVATE).edit()
                    .putBoolean("activated", false).remove("backend").remove("shell_uid")
                    .remove("activation_boot_count").remove("activated_elapsed_realtime").apply()
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("state", "idle").putString("result", "").remove("found_host").putInt("found_port", -1).apply()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                stopConnectionHeartbeat()
                ShellMonitorEventBus.publish("连接", "开始无线调试配对")
                try {
                    verifyingConnection = false
                    ShellRuntimeTracker.stop(this)
                    AdbSessionManager.close()
                    mdns?.stop()
                    mdns = null
                    connectMdns?.stop()
                    connectMdns = null
                    getSharedPreferences("saltfish_activation", MODE_PRIVATE).edit()
                        .putBoolean("activated", false).remove("backend").remove("shell_uid")
                        .remove("activation_boot_count").remove("activated_elapsed_realtime").apply()
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString("state", "searching").putString("result", "")
                        .putBoolean("auto_capture_submitted", false)
                        .remove("found_host").putInt("found_port", -1).apply()
                    startAsForeground(searchingNotification())
                    val pairingPrefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                    if (pairingPrefs.getBoolean("paired", false)) {
                        // The ADB key was paired previously. Discover the connect
                        // endpoint and reconnect directly without asking for a code again.
                        pairingPrefs.edit().putString("state", "connecting").apply()
                        startAsForeground(workingNotification())
                        startAdbConnectDiscovery()
                    } else {
                        if (mdns == null) {
                            mdns = AdbMdns(this, AdbMdns.TLS_PAIRING, observer).also { it.start() }
                        }
                        serviceScope.launch {
                            kotlinx.coroutines.delay(120_000)
                            val state = getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "idle")
                            if (state == "searching") {
                                mdns?.stop()
                                finishWithMessage(getString(R.string.pairing_search_timeout))
                            }
                        }
                    }
                } catch (error: Throwable) {
                    Log.e("SaltfishAdbPairing", "Unable to start wireless pairing discovery", error)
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
                            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("paired", true).apply()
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
        return if (currentState in setOf("searching", "found", "working", "connecting", "connected")) {
            // Keep the authenticated Shell foreground service restartable. On process
            // reclamation the null-intent branch rebuilds the TLS connection from
            // the persisted ADB key and verifies UID 2000 again.
            START_STICKY
        } else {
            START_NOT_STICKY
        }
    }

    private fun startAdbConnectDiscovery() {
        connectMdns?.stop()
        connectMdns = AdbMdns(this, AdbMdns.TLS_CONNECT, connectObserver).also { it.start() }
        serviceScope.launch {
            kotlinx.coroutines.delay(60_000)
            if (getSharedPreferences(PREFS, MODE_PRIVATE).getString("state", "") == "connecting") {
                connectMdns?.stop()
                connectMdns = null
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
                AdbSessionManager.install(client, this)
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
            ShellRuntimeTracker.start(this)
            startConnectionHeartbeat()
            ShellMonitorEventBus.publish("连接", "ADB Shell 已连接，身份验证通过（UID 2000）")
            getSharedPreferences("saltfish_activation", MODE_PRIVATE).edit()
                .putBoolean("activated", true)
                .putString("backend", "adb_shell")
                .putInt("shell_uid", uid)
                .putInt("activation_boot_count", runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1))
                .putLong("activated_elapsed_realtime", SystemClock.elapsedRealtime())
                .apply()
            finishWithMessage(getString(R.string.activation_connected), success = true)
        } else {
            result.exceptionOrNull()?.let {
                Log.w("SaltfishAdbPairing", "ADB Shell verification failed", it)
                ShellMonitorEventBus.publish("连接失败", it.message ?: "ADB Shell 身份验证失败", isError = true)
            }
            finishWithMessage(
                if (uid != null) getString(R.string.pairing_unexpected_uid, uid)
                else getString(R.string.pairing_connect_failed),
            )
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
        if (success) {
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
        ShellRuntimeTracker.stop(this)
        AdbSessionManager.close()
        val activationPrefs = getSharedPreferences("saltfish_activation", MODE_PRIVATE)
        if (activationPrefs.getString("backend", null) == "adb_shell") {
            activationPrefs.edit()
                .putBoolean("activated", false)
                .remove("backend")
                .remove("shell_uid")
                .remove("activation_boot_count")
                .remove("activated_elapsed_realtime")
                .apply()
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
