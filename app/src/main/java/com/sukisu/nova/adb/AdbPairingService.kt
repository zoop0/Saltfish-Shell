package com.sukisu.nova.adb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.sukisu.nova.R
import com.sukisu.nova.adbplugin.AdbPluginManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 主应用侧激活调度服务。
 *
 * 所有无线调试配对/连接已全部交给插件的 Stellar 无线调试框架
 * （AdbKey / AdbMdns / AdbPairingClient / AdbClient）；本服务只负责：
 *  - 前台通知与进度展示
 *  - 接收无障碍/通知栏输入的 6 位配对码并转交插件
 *  - 配对成功后调用插件连接并写入真实激活状态
 * 不再保存主应用自己的 ADB 密钥，也不再执行任何端口扫描/配对协议。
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
        const val PREFS = "saltfish_pairing_state"

        private const val EXTRA_PORT = "pairing_port"
        private const val EXTRA_CODE = "pairing_code_extra"
        private const val EXTRA_HOST = "pairing_host_extra"
        private const val INPUT_CODE = "pairing_code"
        private const val CHANNEL = "saltfish_adb_pairing_v2"
        private const val NOTIFICATION_ID = 721
        private const val REPLY_REQUEST = 731
        private const val OPEN_REQUEST = 732
        private const val CODE_TTL_MS = 120_000L
        private const val TAG = "AdbPairingService"

        fun replyIntent(context: Context, host: String, port: Int, code: String) =
            Intent(context, AdbPairingService::class.java)
                .setAction(ACTION_REPLY)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PORT, port)
                .putExtra(EXTRA_CODE, code)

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

        fun notifyPendingCodeQueued() {
            val instance = activeInstance ?: return
            instance.mainHandler.post { instance.consumePendingCode() }
        }

        fun isPairingServiceRunning(): Boolean = activeInstance != null
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private var processing = false
    private var pendingListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        createChannel()
        pendingListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_PENDING_CODE) mainHandler.post { consumePendingCode() }
        }
        prefs.registerOnSharedPreferenceChangeListener(pendingListener)
    }

    override fun onDestroy() {
        pendingListener?.let { prefs.unregisterOnSharedPreferenceChangeListener(it) }
        if (activeInstance === this) activeInstance = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_HOLD
        try {
            startAsForeground(workingNotification("正在准备 Stellar 无线调试…"))
        } catch (_: Throwable) {
        }
        when (action) {
            ACTION_START, ACTION_REPAIR -> serviceScope.launch {
                if (action == ACTION_REPAIR) {
                    runCatching { AdbPluginManager.resetKey() }
                }
                startNoDebugFlow()
            }
            ACTION_REPLY -> {
                val remote = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT_CODE)?.toString().orEmpty()
                val code = remote.ifBlank { intent?.getStringExtra(EXTRA_CODE).orEmpty() }.trim()
                val host = intent?.getStringExtra(EXTRA_HOST).orEmpty().ifBlank { "127.0.0.1" }
                val port = intent?.getIntExtra(EXTRA_PORT, -1) ?: -1
                if (code.matches(Regex("\\d{6}"))) {
                    // 通知栏 RemoteInput 输入：等插件 Stellar mDNS 发现配对端口。
                    prefs.edit()
                        .putString(KEY_PENDING_CODE, code)
                        .putString("captured_pair_host", host)
                        .putLong(KEY_CODE_CAPTURED_AT, System.currentTimeMillis())
                        .apply {
                            if (port > 0) putInt("found_port", port) else remove("found_port")
                        }
                        .apply()
                }
                consumePendingCode()
            }
            ACTION_TCP_CONNECT -> serviceScope.launch {
                val host = intent?.getStringExtra(EXTRA_HOST).orEmpty().ifBlank { DEFAULT_TCP_HOST }
                val port = intent?.getIntExtra(EXTRA_PORT, DEFAULT_TCP_PORT) ?: DEFAULT_TCP_PORT
                prefs.edit().putString(KEY_TRANSPORT, TRANSPORT_TCP).putString(KEY_TCP_HOST, host).putInt(KEY_TCP_PORT, port).apply()
                connectViaPlugin(host, port, tcp = true)
            }
            ACTION_RECONNECT -> serviceScope.launch { reconnect() }
            ACTION_DISCONNECT -> serviceScope.launch { disconnectAll() }
            ACTION_HOLD -> {
                if (prefs.getString("state", "") == "connected") {
                    runCatching { startAsForeground(connectedNotification()) }
                }
            }
        }
        return START_STICKY
    }

    // ---- Stellar 免调试配对流程 -------------------------------------------------

    private suspend fun startNoDebugFlow() {
        prefs.edit()
            .putString("state", "pairing")
            .putString("result", "正在等待系统无线调试配对码（Stellar mDNS 发现 / 无障碍自动读取）")
            .putBoolean(KEY_NEEDS_WIRELESS, true)
            .apply()
        runCatching { startAsForeground(inputNotification()) }
        if (!ensurePluginBound()) return
        runCatching { PairingCodeAccessibilityService.setCaptureActive(this, true) }
        consumePendingCode()
    }

    private fun ensurePluginBound(): Boolean {
        val compat = AdbPluginManager.quickCompatibilityError()
        if (compat != 0) {
            fail("需要安装或更新咸鱼 ADB 服务插件（错误 $compat）")
            return false
        }
        if (!AdbPluginManager.ensureBoundSync(9000L)) {
            fail("插件服务绑定失败，请重试")
            return false
        }
        return true
    }

    private suspend fun ensurePluginReady(): Boolean {
        if (!ensurePluginBound()) return false
        val env = AdbPluginManager.checkEnvironment()
        if (!env.ok) {
            fail(env.message.ifBlank { "无线调试环境检查失败" })
            return false
        }
        return true
    }

    private fun consumePendingCode() {
        if (processing) return
        val code = prefs.getString(KEY_PENDING_CODE, null)?.trim().orEmpty()
        if (!code.matches(Regex("\\d{6}"))) return
        val capturedAt = prefs.getLong(KEY_CODE_CAPTURED_AT, 0L)
        if (capturedAt > 0L && System.currentTimeMillis() - capturedAt > CODE_TTL_MS) {
            prefs.edit().remove(KEY_PENDING_CODE).apply()
            return
        }
        processing = true
        serviceScope.launch {
            try {
                runCatching { startAsForeground(workingNotification("Stellar 正在配对…")) }
                var pairPort = prefs.getInt("found_port", -1)
                val host = prefs.getString("captured_pair_host", null).orEmpty().ifBlank { "127.0.0.1" }
                if (pairPort !in 1..65535) {
                    val discovered = AdbPluginManager.discoverPairingPort()
                    pairPort = discovered.json?.optInt("port", -1) ?: -1
                }
                if (pairPort !in 1..65535) {
                    fail("未发现无线调试配对服务：请保持系统「使用配对码配对设备」弹窗打开后重试")
                    return@launch
                }
                val pair = AdbPluginManager.pairDevice(host, pairPort, code)
                if (!pair.ok) {
                    fail(pair.message.ifBlank { "配对失败：配对码错误或配对服务已关闭" })
                    return@launch
                }
                prefs.edit().remove(KEY_PENDING_CODE).remove("found_port").apply()
                pairFinished()
            } finally {
                processing = false
            }
        }
    }

    /** Stellar 配对成功后：mDNS 搜索 _adb-tls-connect._tcp，连接并校验 uid=2000。 */
    private suspend fun pairFinished() {
        runCatching { startAsForeground(workingNotification("配对成功，Stellar 正在搜索连接服务…")) }
        prefs.edit().putString("state", "connecting").putString("result", "配对成功，正在连接 ADB Shell").apply()
        val sys = AdbPluginManager.detectSystemPort()
        val port = sys.json?.optInt("port", -1) ?: -1
        if (port !in 1..65535) {
            fail("配对成功但未发现连接服务：请保持无线调试开启后点击重连")
            return
        }
        val host = sys.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }
        connectViaPlugin(host, port, tcp = false)
    }

    private suspend fun connectViaPlugin(host: String, port: Int, tcp: Boolean) {
        runCatching { startAsForeground(workingNotification("Stellar 正在连接 ADB Shell…")) }
        prefs.edit().putString("state", "connecting").apply()
        val result = AdbPluginManager.connectDevice(host, port)
        if (!result.ok) {
            fail(result.message.ifBlank { "ADB 连接失败（错误 ${result.code}）" })
            if (!tcp) prefs.edit().putBoolean(KEY_NEEDS_WIRELESS, true).apply()
            return
        }
        val json = result.json
        val uid = json?.optInt("uid", -1) ?: -1
        if (uid != 2000 && uid != 0) {
            fail("Shell 权限校验失败：UID $uid")
            return
        }
        val model = json?.optString("deviceModel").orEmpty().ifBlank { Build.MODEL }
        prefs.edit()
            .putString("state", "connected")
            .putString("result", getString(R.string.activation_connected))
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .putString(KEY_TRANSPORT, if (tcp) TRANSPORT_TCP else TRANSPORT_WIRELESS)
            .putString(KEY_TCP_HOST, host)
            .putInt(KEY_TCP_PORT, port)
            .apply()
        getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE).edit()
            .putBoolean("activated", true)
            .putString("backend", "adb_shell")
            .putInt("shell_uid", uid)
            .putString("last_method", if (tcp) "TCP" else "WIRELESS")
            .putString("last_plugin_host", host)
            .putInt("last_plugin_port", port)
            .putString("last_device_model", model)
            .apply()
        AdbSessionManager.installPluginSession()
        runCatching { PairingCodeAccessibilityService.setCaptureActive(this, false) }
        runCatching { startAsForeground(connectedNotification()) }
        Log.i(TAG, "Stellar ADB connected via plugin: $host:$port uid=$uid model=$model")
    }

    private suspend fun reconnect() {
        if (!ensurePluginReady()) return
        val sys = AdbPluginManager.detectSystemPort()
        val port = sys.json?.optInt("port", -1) ?: -1
        if (port !in 1..65535) {
            fail("未发现连接服务，请确认无线调试开启或重新配对")
            return
        }
        connectViaPlugin(sys.json?.optString("host").orEmpty().ifBlank { "127.0.0.1" }, port, tcp = false)
    }

    private suspend fun disconnectAll() {
        runCatching { AdbPluginManager.disconnectAsync() }
        AdbSessionManager.close()
        prefs.edit()
            .putString("state", "disconnected")
            .putString("result", "已断开 ADB 连接")
            .putBoolean(KEY_NEEDS_WIRELESS, false)
            .apply()
        getSharedPreferences(ShellUptime.PREFS, MODE_PRIVATE).edit()
            .putBoolean("activated", false)
            .putString("backend", "")
            .apply()
        runCatching { PairingCodeAccessibilityService.setCaptureActive(this, false) }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun fail(message: String) {
        Log.w(TAG, "activation failed: $message")
        prefs.edit()
            .putString("state", "error")
            .putString("result", message)
            .putBoolean(KEY_NEEDS_WIRELESS, true)
            .apply()
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, errorNotification(message))
        }
    }

    // ---- Notifications -------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "无线调试激活", NotificationManager.IMPORTANCE_HIGH).apply {
                        setSound(null, null)
                        setShowBadge(false)
                        setAllowBubbles(false)
                    },
                )
            }
        }
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun openAppIntent(): PendingIntent {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: Intent()
        return PendingIntent.getActivity(
            this, OPEN_REQUEST, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun baseBuilder(title: String, text: String): Notification.Builder {
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        return b
    }

    private fun workingNotification(text: String): Notification =
        baseBuilder("Saltfish Shell · Stellar 无线调试", text).build()

    private fun connectedNotification(): Notification =
        baseBuilder("Saltfish Shell", "已激活 · 工作中（Stellar 无线调试）").build()

    private fun errorNotification(message: String): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Saltfish Shell · 激活失败")
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()

    private fun replyNotificationAction(): Notification.Action {
        val remoteInput = RemoteInput.Builder(INPUT_CODE).setLabel("6 位配对码").build()
        val intent = Intent(this, AdbPairingService::class.java).setAction(ACTION_REPLY)
        val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.getForegroundService(this, REPLY_REQUEST, intent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } else {
            PendingIntent.getService(this, REPLY_REQUEST, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        }
        return Notification.Action.Builder(null, "输入配对码", pi).addRemoteInput(remoteInput).build()
    }

    private fun inputNotification(): Notification =
        baseBuilder("等待系统无线调试配对码", "打开系统「使用配对码配对设备」弹窗，Stellar 将自动发现配对服务并完成配对")
            .addAction(replyNotificationAction())
            .build()
}
