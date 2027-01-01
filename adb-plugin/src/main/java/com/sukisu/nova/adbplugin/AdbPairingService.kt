/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * Source: https://github.com/roro2239/Stellar (MPL-2.0)
 * Modified for Saltfish Shell: package renamed to
 * com.sukisu.nova.stellaradb / com.sukisu.nova.adbplugin, Android/Compose
 * integration and Saltfish's UI/theme flow.
 */
package com.sukisu.nova.adbplugin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.sukisu.nova.stellaradb.AdbClient
import com.sukisu.nova.stellaradb.AdbMdns
import com.sukisu.nova.stellaradb.AdbPairingClient
import com.sukisu.nova.stellaradb.StellarWireless
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Stellar 无线调试配对服务（直接对照 roro.stellar.manager.adb.AdbPairingService）。
 *
 * 完整沿用 Stellar 流程：mDNS 搜索 _adb-tls-pairing._tcp → 通知 RemoteInput 输入
 * 配对码 → Stellar AdbPairingClient 配对 → mDNS 搜索 _adb-tls-connect._tcp →
 * Stellar AdbClient 执行 pm grant WRITE_SECURE_SETTINGS → 回到插件激活页自动连接。
 */
class AdbPairingService : Service() {
    companion object {
        const val STATE_PREFS = "stellar_pairing"
        const val KEY_PENDING_CODE = "pending_code"
        const val KEY_PENDING_PORT = "pending_port"
        const val KEY_AUTO_CAPTURE = "auto_capture"
        const val EXTRA_AUTO_CAPTURE = "auto_capture"
        const val EXTRA_AUTO_PORT = "auto_connect_port"
        const val EXTRA_AUTO_METHOD = "auto_method"

        private const val TAG = "SaltfishStellarPairing"
        private const val CHANNEL = "stellar_adb_pairing"
        private const val ALERT_CHANNEL = "stellar_adb_pairing_alert"
        private const val NOTIFICATION_ID = 1
        private const val ALERT_NOTIFICATION_ID = 2
        private const val REQUEST_STOP = 2
        private const val REQUEST_RETRY = 3
        private const val REQUEST_STOP_RETRY = 4
        private const val REQUEST_REPLY = 5
        private const val ACTION_START = "stellar.start"
        private const val ACTION_STOP = "stellar.stop"
        private const val ACTION_STOP_RETRY = "stellar.stop_retry"
        private const val ACTION_REPLY = "stellar.reply"
        private const val INPUT_RESULT_KEY = "pairing_code"
        private const val EXTRA_PORT = "pairing_port"

        @Volatile
        private var instance: AdbPairingService? = null

        fun startIntent(context: Context, autoCapture: Boolean = false): Intent =
            Intent(context, AdbPairingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_AUTO_CAPTURE, autoCapture)

        fun stopIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(ACTION_STOP)

        private fun stopRetryIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(ACTION_STOP_RETRY)

        private fun replyIntent(context: Context, port: Int): Intent =
            Intent(context, AdbPairingService::class.java)
                .setAction(ACTION_REPLY)
                .putExtra(EXTRA_PORT, port)

        /** 无障碍自动读取配对码后交给正在运行的 Stellar 配对服务处理。 */
        fun submitCapturedCode(context: Context, code: String, port: Int) {
            val clean = code.filter(Char::isDigit).take(6)
            if (clean.length != 6) return
            context.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PENDING_CODE, clean)
                .putInt(KEY_PENDING_PORT, port)
                .apply()
            instance?.takePendingCode()
        }
    }

    private var adbMdns: AdbMdns? = null
    private var connectMdns: AdbMdns? = null
    private val handler = Handler(Looper.getMainLooper())
    private var discoveredPort = -1
    private var started = false
    private var pairingInProgress = false
    private var autoCapture = false

    private val statePrefs by lazy { getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE) }

    private val pairingObserver: (Int) -> Unit = { port ->
        Log.i(TAG, "Stellar mDNS 发现配对端口: $port")
        if (port > 0) {
            discoveredPort = port
            statePrefs.edit().putInt("found_port", port).apply()
            updateInputNotification(port)
            takePendingCode()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        PluginRuntime.appContext = applicationContext
        runCatching {
            val wifi = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            wifi?.createMulticastLock("stellar-pairing-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Stellar 无线调试配对", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                setShowBadge(false)
                setAllowBubbles(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, "Stellar 配对提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                setShowBadge(true)
                enableVibration(true)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = when (intent?.action) {
            ACTION_START -> {
                autoCapture = intent.getBooleanExtra(EXTRA_AUTO_CAPTURE, false)
                statePrefs.edit().putBoolean(KEY_AUTO_CAPTURE, autoCapture).apply()
                if (autoCapture) PairingCodeAccessibilityService.setCaptureActive(this, true)
                onStartSearch()
            }
            ACTION_REPLY -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(INPUT_RESULT_KEY)?.toString().orEmpty()
                val port = intent.getIntExtra(EXTRA_PORT, -1).takeIf { it > 0 } ?: discoveredPort
                if (port > 0) {
                    onInput(code, port)
                } else {
                    statePrefs.edit().putString(KEY_PENDING_CODE, code.filter(Char::isDigit).take(6)).apply()
                    // Port was not discovered yet. Restart Stellar mDNS instead of
                    // dropping the code; takePendingCode() pairs as soon as the
                    // pairing service port appears.
                    stopSearch()
                    adbMdns?.destroy()
                    adbMdns = null
                    onStartSearch()
                }
            }
            ACTION_STOP -> onStopSearchNotification()
            ACTION_STOP_RETRY -> {
                stopSearch()
                adbMdns?.destroy()
                adbMdns = null
                onStartSearch()
            }
            else -> return START_NOT_STICKY
        }
        runCatching { promote(notification) }
        return START_REDELIVER_INTENT
    }

    private fun promote(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startSearch() {
        if (started || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        started = true
        adbMdns = AdbMdns(
            context = this,
            serviceType = AdbMdns.TLS_PAIRING,
            observer = pairingObserver,
            onMaxRefresh = { onSearchMaxRefresh() },
            // Keep Stellar's default budget (100 refreshes, ~50 s): users often
            // need more than 10 s to open the system pairing dialog. Stopping
            // early was why entering the code could never complete pairing.
        ).apply { start() }
        takePendingCode()
    }

    private fun stopSearch() {
        if (!started) return
        started = false
        runCatching { adbMdns?.stop() }
    }

    private fun onStartSearch(): Notification {
        started = false
        startSearch()
        return searchingNotification
    }

    private fun onStopSearchNotification(): Notification = createManualInputNotification(discoveredPort)

    private fun onSearchMaxRefresh() {
        stopSearch()
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("未找到无线调试配对服务")
            .setContentText("请确认已开启无线调试，并打开“使用配对码配对设备”弹窗后重试")
            .addAction(retryAction)
            .build()
        runCatching { promote(notification) }
            .onFailure { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification) }
    }

    /** 优先使用无障碍抓到的配对弹窗端口；否则等待 Stellar mDNS 发现。 */
    private fun takePendingCode() {
        if (pairingInProgress) return
        val code = statePrefs.getString(KEY_PENDING_CODE, null)?.filter(Char::isDigit)?.take(6).orEmpty()
        if (code.length != 6) return
        val capturedPort = statePrefs.getInt(KEY_PENDING_PORT, -1).takeIf { it in 1..65535 }
        val port = capturedPort ?: discoveredPort
        if (port > 0) {
            statePrefs.edit().remove(KEY_PENDING_CODE).apply()
            onInput(code, port)
        }
    }

    private fun onInput(code: String, port: Int): Notification {
        val clean = code.filter(Char::isDigit).take(6)
        if (clean.length != 6 || port !in 1..65535 || pairingInProgress) {
            return createManualInputNotification(discoveredPort)
        }
        pairingInProgress = true
        stopSearch()
        GlobalScope.launch(Dispatchers.IO) {
            val key = runCatching { PluginRuntime.adbKey }.getOrNull()
            if (key == null) {
                handler.post { handlePairResult(false) }
                return@launch
            }
            val result = runCatching {
                AdbPairingClient("127.0.0.1", port, clean, key).use { it.start() }
            }
            handler.post { handlePairResult(result.getOrDefault(false)) }
        }
        return workingNotification
    }

    private fun handlePairResult(success: Boolean) {
        pairingInProgress = false
        if (success) {
            Log.i(TAG, "Stellar 配对成功，开始搜索连接服务")
            statePrefs.edit().putString("state", "paired").apply()
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("配对成功")
                .setContentText("正在通过 Stellar mDNS 搜索连接端口…")
                .setOngoing(true)
                .build()
            runCatching { promote(notification) }
            searchConnectService()
        } else {
            Log.w(TAG, "Stellar 配对失败，等待重新输入配对码")
            val failure = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle("配对失败，正在重试")
                .setContentText("请重新打开系统“使用配对码配对设备”弹窗并输入新的 6 位配对码")
                .setOngoing(true)
                .build()
            runCatching { promote(failure) }
            // The old pairing port belongs to the closed dialog and cannot be
            // reused. Ask for a fresh pairing dialog and discovery cycle.
            discoveredPort = -1
            statePrefs.edit().remove("found_port").apply()
            if (autoCapture) {
                PairingCodeAccessibilityService.setCaptureActive(this, true)
            } else {
                stopSearch()
                adbMdns?.destroy()
                adbMdns = null
                handler.postDelayed({ runCatching { promote(onStartSearch()) } }, 1500L)
            }
        }
    }

    private fun searchConnectService() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        connectMdns?.destroy()
        connectMdns = AdbMdns(
            context = this,
            serviceType = AdbMdns.TLS_CONNECT,
            observer = { port ->
                Log.i(TAG, "Stellar mDNS 发现连接端口: $port")
                if (port > 0) {
                    connectMdns?.destroy()
                    connectMdns = null
                    handler.post { onConnectServiceFound(port) }
                }
            },
            onMaxRefresh = {
                handler.post {
                    val systemPort = StellarWireless.systemAdbPort()
                    if (systemPort in 1..65535) onConnectServiceFound(systemPort) else onConnectNotFound()
                }
            },
            // Stellar default budget (~50 s); short 10 s windows made slow
            // devices miss the connect port right after pairing.
        ).apply { start() }
    }

    private fun onConnectServiceFound(port: Int) {
        PluginRuntime.prefs.edit().putString("tcpip_port", port.toString()).apply()
        grantSecureSettingsAndNavigate(port)
    }

    private fun grantSecureSettingsAndNavigate(port: Int) {
        GlobalScope.launch(Dispatchers.IO) {
            runCatching {
                val key = PluginRuntime.adbKey
                var waited = 0L
                while (waited < 5000L) {
                    if (StellarWireless.portOpen("127.0.0.1", port, 400)) break
                    delay(200L)
                    waited += 200L
                }
                AdbClient("127.0.0.1", port, key).use { client ->
                    client.connect()
                    client.shellCommand("pm grant $packageName android.permission.WRITE_SECURE_SETTINGS") { output ->
                        Log.d(TAG, "WRITE_SECURE_SETTINGS: ${String(output)}")
                    }
                }
            }.onFailure { Log.w(TAG, "Stellar 授权步骤失败，继续交给连接流程校验", it) }
            handler.post { navigateToActivation(port) }
        }
    }

    private fun navigateToActivation(port: Int) {
        val intent = Intent().setClassName(packageName, "com.sukisu.nova.adbplugin.ActivationActivity").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_AUTO_PORT, port)
            putExtra(EXTRA_AUTO_METHOD, if (autoCapture) "NO_DEBUG" else "WIRELESS")
        }
        runCatching { startActivity(intent) }.onFailure { Log.w(TAG, "打开插件激活页失败", it) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        statePrefs.edit().putString("state", "connected").apply()
        stopSelf()
    }

    private fun onConnectNotFound() {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("未找到 ADB 连接服务")
            .setContentText("请打开插件激活页手动重试 Stellar 无线调试")
            .setAutoCancel(true)
            .build()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        stopSelf()
    }

    private fun updateInputNotification(port: Int) {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("已发现 Stellar 配对服务")
            .setContentText("点击输入系统配对弹窗中的 6 位配对码")
            .addAction(replyAction(port))
            .build()
        runCatching { promote(notification) }
            .onFailure { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification) }
    }

    private val stopAction: Notification.Action by lazy {
        Notification.Action.Builder(
            null,
            "停止搜索",
            PendingIntent.getService(this, REQUEST_STOP, stopIntent(this), PendingIntent.FLAG_IMMUTABLE),
        ).build()
    }

    private val retryAction: Notification.Action by lazy {
        Notification.Action.Builder(
            null,
            "重试",
            PendingIntent.getService(
                this, REQUEST_RETRY,
                startIntent(this, autoCapture),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        ).build()
    }

    private val stopRetryAction: Notification.Action by lazy {
        Notification.Action.Builder(
            null,
            "找不到配对服务",
            PendingIntent.getService(this, REQUEST_STOP_RETRY, stopRetryIntent(this), PendingIntent.FLAG_IMMUTABLE),
        ).build()
    }

    private fun replyAction(port: Int): Notification.Action {
        val remoteInput = RemoteInput.Builder(INPUT_RESULT_KEY).setLabel("6 位配对码").build()
        val pendingIntent = PendingIntent.getService(
            this,
            REQUEST_REPLY,
            replyIntent(this, port),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(null, "输入配对码", pendingIntent)
            .addRemoteInput(remoteInput)
            .build()
    }

    private val searchingNotification: Notification by lazy {
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("正在搜索 Stellar 配对服务…")
            .setContentText("请打开系统无线调试页，点击“使用配对码配对设备”")
            .addAction(stopAction)
            .addAction(stopRetryAction)
            .build()
    }

    private fun createManualInputNotification(port: Int): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(if (port > 0) "已找到配对服务" else "未找到配对服务")
            .setContentText(if (port > 0) "点击输入 6 位配对码" else "请确认系统配对弹窗仍打开后重试")
            .addAction(if (port > 0) replyAction(port) else retryAction)
            .build()

    private val workingNotification: Notification by lazy {
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("正在通过 Stellar 配对…")
            .setContentText("正在校验 6 位配对码并交换密钥")
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        handler.removeCallbacksAndMessages(null)
        stopSearch()
        adbMdns?.destroy()
        adbMdns = null
        connectMdns?.destroy()
        connectMdns = null
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
