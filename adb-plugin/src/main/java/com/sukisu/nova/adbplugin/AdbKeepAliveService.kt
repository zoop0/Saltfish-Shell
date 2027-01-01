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
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.sukisu.nova.stellaradb.AdbClient
import com.sukisu.nova.stellaradb.AdbMdns
import com.sukisu.nova.stellaradb.StellarWireless

/**
 * 插件进程内的前台保活服务（Stellar 自启动守护思路的 Android 服务实现）：
 * - 常驻前台进程，降低被系统回收的概率；
 * - 持有 Wi-Fi / MulticastLock，保持本地 ADB 端口与 mDNS 可用；
 * - 每 8 秒对当前会话执行真实 `id` 校验，失效时用上次端口、系统端口或
 *   Stellar mDNS 自动重连，连接恢复后继续承接主应用的 Shell 命令。
 */
class AdbKeepAliveService : Service() {
    companion object {
        private const val TAG = "SaltfishKeepAlive"
        private const val CHANNEL = "saltfish_adb_keepalive"
        private const val NOTIFICATION_ID = 10104
        private const val KEY_LAST_PORT = "last_connect_port"
        private const val HOST_ADB_PORT = 5037

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, AdbKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            }.onFailure { Log.w(TAG, "start keepalive failed", it) }
        }
    }

    @Volatile
    private var running = true
    @Volatile
    private var connected = false
    private var loop: Thread? = null
    private var attempt = 0
    private var multicastLock: WifiManager.MulticastLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        PluginRuntime.appContext = applicationContext
        acquireLocks()
        createChannel()
        running = true
        connected = synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient != null }
        loop = Thread({ keepAliveLoop() }, "saltfish-adb-keepalive").apply {
            isDaemon = true
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        connected = synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient != null }
        runCatching { startForegroundCompat(buildNotification()) }
            .onFailure { Log.w(TAG, "startForeground failed", it) }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户划掉任务卡片时主动把保活服务重新拉回，继续维持 ADB 会话。
        super.onTaskRemoved(rootIntent)
        start(applicationContext)
    }

    override fun onDestroy() {
        running = false
        runCatching { multicastLock?.release() }
        runCatching { wifiLock?.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        runCatching {
            val wifi = applicationContext.getSystemService(WifiManager::class.java)
            if (multicastLock == null) {
                multicastLock = wifi?.createMulticastLock("saltfish-adb-keepalive-mdns")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
            if (wifiLock == null) {
                @Suppress("DEPRECATION")
                wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "saltfish-adb-keepalive")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "咸鱼 ADB 保活服务", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                },
            )
        }
    }

    private fun buildNotification(): Notification {
        val title = if (connected) "咸鱼 ADB 服务 · 运行中" else "咸鱼 ADB 服务 · 自动重连中"
        val text = if (connected) "Stellar 无线调试会话保活中" else "等待无线调试端口恢复"
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun keepAliveLoop() {
        while (running) {
            try {
                val active = synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient }
                val verified = active != null && StellarWireless.verifyUid(active) != null
                if (verified) {
                    if (!connected) {
                        connected = true
                        updateNotification()
                    }
                    if (PluginRuntime.prefs.getBoolean("paired", false)) {
                        PluginRuntime.prefs.edit().putLong("last_alive_at", System.currentTimeMillis()).apply()
                    }
                    attempt = 0
                    Thread.sleep(8_000L)
                    continue
                }
                if (connected) {
                    connected = false
                    updateNotification()
                }
                if (active != null) {
                    runCatching { active.close() }
                    synchronized(PluginRuntime.stateLock) {
                        if (PluginRuntime.activeClient === active) {
                            PluginRuntime.activeClient = null
                            PluginRuntime.activePort = -1
                        }
                    }
                }
                if (reconnect()) {
                    connected = true
                    updateNotification()
                    attempt = 0
                } else {
                    attempt++
                }
                Thread.sleep(if (connected) 8_000L else 6_000L)
            } catch (_: InterruptedException) {
                break
            } catch (t: Throwable) {
                Log.w(TAG, "keepalive loop error", t)
                runCatching { Thread.sleep(5_000L) }
            }
        }
    }

    private fun reconnect(): Boolean {
        val key = runCatching { PluginRuntime.adbKey }.getOrNull() ?: return false
        val ports = LinkedHashSet<Int>()
        PluginRuntime.prefs.getInt(KEY_LAST_PORT, -1).takeIf { valid(it) }?.let(ports::add)
        PluginRuntime.prefs.getString("tcpip_port", "").orEmpty().toIntOrNull()?.takeIf { valid(it) }?.let(ports::add)
        StellarWireless.systemAdbPort().takeIf { valid(it) }?.let(ports::add)
        // mDNS 探测成本较高，缓存的端口都失败时每隔一轮再试一次。
        if (attempt % 2 == 1 || ports.isEmpty()) {
            val mdnsPort = runCatching {
                kotlinx.coroutines.runBlocking {
                    StellarWireless.discoverPort(applicationContext, AdbMdns.TLS_CONNECT, 3_500L)
                }
            }.getOrDefault(-1)
            if (valid(mdnsPort)) ports.add(mdnsPort)
        }
        for (port in ports) {
            val client = AdbClient("127.0.0.1", port, key)
            try {
                client.connect(allowAuthPrompt = false)
                val uid = StellarWireless.verifyUid(client)
                if (uid == 2000 || uid == 0) {
                    synchronized(PluginRuntime.stateLock) {
                        runCatching { PluginRuntime.activeClient?.close() }
                        PluginRuntime.activeClient = client
                        PluginRuntime.activeHost = "127.0.0.1"
                        PluginRuntime.activePort = port
                    }
                    PluginRuntime.prefs.edit()
                        .putString("last_connect_host", "127.0.0.1")
                        .putInt(KEY_LAST_PORT, port)
                        .putBoolean("paired", true)
                        .apply()
                    Log.i(TAG, "reconnected ADB session on port $port uid=$uid")
                    return true
                }
                runCatching { client.close() }
            } catch (t: Throwable) {
                runCatching { client.close() }
            }
        }
        return false
    }

    private fun valid(port: Int): Boolean = port in 1..65535 && port != HOST_ADB_PORT
}
