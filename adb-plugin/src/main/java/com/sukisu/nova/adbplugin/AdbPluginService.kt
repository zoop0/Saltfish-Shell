package com.sukisu.nova.adbplugin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.sukisu.nova.stellaradb.AdbAuthRequiredException
import com.sukisu.nova.stellaradb.AdbClient
import com.sukisu.nova.stellaradb.AdbInvalidPairingCodeException
import com.sukisu.nova.stellaradb.AdbMdns
import com.sukisu.nova.stellaradb.AdbPairingClient
import com.sukisu.nova.stellaradb.AdbShellV2UnsupportedException
import com.sukisu.nova.stellaradb.StellarWireless
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/**
 * 咸鱼 ADB 服务插件（com.sukisu.nova.adbplugin）。
 *
 * 无线调试底层全部切换为 Stellar 无线调试框架：
 * 密钥 = Stellar AdbKey(PreferenceAdbKeyStore, "stellar")
 * 发现 = Stellar AdbMdns（_adb-tls-pairing._tcp / _adb-tls-connect._tcp，仅本机端口）
 * 配对 = Stellar AdbPairingClient
 * 连接 = Stellar AdbClient（TLS + AUTH/CNXT + shell v2）并执行 `id` 校验 UID 2000
 *
 * 旧的固定端口扫描、全端口扫描、手写端口探测与自定义配对逻辑已全部删除。
 */
open class AdbPluginService : Service() {
    override fun onCreate() {
        super.onCreate()
        PluginRuntime.appContext = applicationContext
        // Stellar 无线调试依赖本机 Wi-Fi 组播发现 mDNS 服务。
        runCatching {
            val wifi = applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            wifi?.createMulticastLock("stellar-adb-mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    protected val binder = object : IAdbPlugin.Stub() {
        override fun getPluginVersion(): Int = PLUGIN_VERSION_CODE
        override fun getApiVersion(): Int = API_VERSION
        override fun getPluginName(): String = getString(R.string.plugin_name)

        override fun checkEnvironment(callback: IAdbCallback?) = runAsync { doCheckEnvironment(callback) }
        override fun detectSystemPort(callback: IAdbCallback?) = runAsync { doDetectSystemPort(callback) }
        override fun discoverPairingPort(callback: IAdbCallback?) = runAsync { doDiscoverPairingPort(callback) }

        override fun scanFixedPorts(ports: IntArray?, concurrency: Int, timeoutMs: Int, callback: IAdbCallback?) {
            // Stellar 框架不使用固定端口扫描；保留接口仅返回明确提示。
            safeError(callback, 3002, "已切换 Stellar 无线调试框架：不再扫描固定端口，请使用自动发现或手动输入连接端口")
        }

        override fun scanDynamicPorts(startPort: Int, endPort: Int, concurrency: Int, timeoutMs: Int, callback: IAdbCallback?) {
            safeError(callback, 3002, "已切换 Stellar 无线调试框架：不再全端口扫描，请使用 mDNS/系统端口自动发现")
        }

        override fun pairDevice(host: String?, pairPort: Int, pairCode: String?, callback: IAdbCallback?) =
            runAsync { doPairDevice(host, pairPort, pairCode, callback) }

        override fun connectDevice(host: String?, connectPort: Int, callback: IAdbCallback?) =
            runAsync { doConnectDevice(host, connectPort, callback) }

        override fun executeCommand(command: String?, callback: IAdbCallback?) =
            runAsync { doExecuteCommand(command, callback) }

        override fun executeRootCommand(command: String?, callback: IAdbCallback?) =
            runAsync { doExecuteRootCommand(command, callback) }

        override fun cancelScan() { /* 无扫描任务 */ }

        override fun disconnect(callback: IAdbCallback?) {
            runAsync {
                synchronized(PluginRuntime.stateLock) {
                    runCatching { PluginRuntime.activeClient?.close() }
                    PluginRuntime.activeClient = null
                    PluginRuntime.activePort = -1
                }
                safeSuccess(callback, JSONObject().put("disconnected", true).toString())
            }
        }

        override fun checkPaired(): Boolean = PluginRuntime.hasStoredKey()

        override fun shutdown(callback: IAdbCallback?) {
            runAsync {
                synchronized(PluginRuntime.stateLock) {
                    runCatching { PluginRuntime.activeClient?.close() }
                    PluginRuntime.activeClient = null
                    PluginRuntime.activeHost = "127.0.0.1"
                    PluginRuntime.activePort = -1
                }
                runCatching {
                    PluginRuntime.prefs.edit()
                        .putBoolean("paired", false)
                        .remove("last_connect_port")
                        .remove("last_connect_host")
                        .apply()
                }
                safeSuccess(callback, JSONObject().apply {
                    put("stopped", true)
                    put("framework", "stellar")
                }.toString())
                runCatching {
                    val keepAlive = Intent(applicationContext, AdbKeepAliveService::class.java)
                    applicationContext.stopService(keepAlive)
                }
                stopSelf()
            }
        }

        override fun resetKey(callback: IAdbCallback?) {
            runAsync {
                synchronized(PluginRuntime.stateLock) {
                    runCatching { PluginRuntime.activeClient?.close() }
                    PluginRuntime.activeClient = null
                    PluginRuntime.activeHost = "127.0.0.1"
                    PluginRuntime.activePort = -1
                }
                PluginRuntime.prefs.edit().remove("adbkey").commit()
                PluginRuntime.clearKeyCache()
                safeSuccess(callback, JSONObject().put("reset", true).toString())
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        // 保持共享运行时与已建立的 ADB 连接：配对页退出后主应用会重新绑定。
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        AdbKeepAliveService.start(applicationContext)
        ensureForegroundChannel()
        runCatching { startAsForeground() }.onFailure { Log.w(TAG, "startForeground failed", it) }
        return START_STICKY
    }

    private fun ensureForegroundChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(FG_CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(FG_CHANNEL, "咸鱼 ADB 服务", NotificationManager.IMPORTANCE_LOW),
                )
            }
        }
    }

    private fun startAsForeground() {
        ensureForegroundChannel()
        val connected = synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient != null }
        val notification = Notification.Builder(this, FG_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("咸鱼 ADB 服务（Stellar 无线调试）")
            .setContentText(if (connected) "ADB Shell 会话运行中" else "正在保持 ADB 服务")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(FG_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(FG_NOTIFICATION_ID, notification)
        }
    }

    private fun promoteToForeground() {
        AdbKeepAliveService.start(applicationContext)
        ensureForegroundChannel()
        runCatching {
            val intent = Intent(this, AdbPluginService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        }.onFailure { Log.w(TAG, "startForegroundService rejected", it) }
        runCatching { startAsForeground() }.onFailure { Log.w(TAG, "startAsForeground failed", it) }
    }

    private fun runAsync(block: () -> Unit) {
        runCatching {
            PluginRuntime.executor.execute {
                runCatching(block).onFailure { Log.w(TAG, "plugin task failed", it) }
            }
        }
    }

    // ---- Environment ---------------------------------------------------------

    private fun wirelessSetting(): Int? {
        val resolver = contentResolver
        val global = runCatching { Settings.Global.getString(resolver, "adb_wifi_enabled") }.getOrNull()
        return when (global?.trim()?.lowercase()) {
            "1", "true", "yes", "on", "enabled" -> 1
            "0", "false", "no", "off", "disabled" -> 0
            else -> null
        }
    }

    private fun lastPort(): Int = PluginRuntime.prefs.getInt(KEY_LAST_PORT, -1)
        .takeIf { it in 1..65535 && it != HOST_ADB_PORT } ?: -1

    private fun doCheckEnvironment(callback: IAdbCallback?) {
        val wireless = wirelessSetting()
        val systemPort = StellarWireless.systemAdbPort(applicationContext).takeIf { it in 1..65535 && it != HOST_ADB_PORT } ?: -1
        val last = lastPort()
        if (wireless == 0 && systemPort <= 0 && last <= 0) {
            safeError(callback, 2001, "请在开发者选项中开启无线调试后重试；开启时如弹出网络信任提示请勾选「始终允许在此网络上调试」")
            return
        }
        val json = JSONObject().apply {
            put("wirelessEnabled", wireless == 1 || systemPort > 0 || last > 0)
            put("systemReported", wireless != null)
            put("systemPorts", JSONArray().put(systemPort).takeIf { systemPort > 0 } ?: JSONArray())
            put("mdnsPorts", JSONArray())
            put("lastPort", last)
            put("host", "127.0.0.1")
            put("framework", "stellar")
        }
        safeSuccess(callback, json.toString())
    }

    // ---- Stellar mDNS port discovery / connect verification -------------------

    private fun doDetectSystemPort(callback: IAdbCallback?) {
        fun reportAuthorized(port: Int, host: String, source: String, verified: Boolean) {
            safePortFound(callback, port, source)
            val json = JSONObject().apply {
                put("port", port); put("host", host); put("source", source)
                put("needsPairing", !verified); put("verified", verified); put("framework", "stellar")
                put("ports", JSONArray(listOf(port))); put("hosts", JSONArray(listOf(host)))
            }
            safeSuccess(callback, json.toString())
        }

        // 1) Existing verified connection.
        synchronized(PluginRuntime.stateLock) {
            val client = PluginRuntime.activeClient
            val port = PluginRuntime.activePort
            val host = PluginRuntime.activeHost
            if (client != null && port in 1..65535 && port != HOST_ADB_PORT) {
                val uid = StellarWireless.verifyUid(client)
                if (uid == 2000 || uid == 0) {
                    promoteToForeground()
                    reportAuthorized(port, host, "ACTIVE", true)
                    return
                }
                runCatching { client.close() }
                if (PluginRuntime.activeClient === client) {
                    PluginRuntime.activeClient = null
                    PluginRuntime.activePort = -1
                }
            }
        }

        val wireless = wirelessSetting()
        // 2) Instant path (same order as Stellar StarterViewModel): system
        // reported port first, then the last working port. Never wait for the
        // 6s mDNS timeout before trying a port we already know.
        val quick = LinkedHashMap<Int, String>()
        StellarWireless.systemAdbPort(applicationContext).takeIf { it in 1..65535 && it != HOST_ADB_PORT }
            ?.let { quick.putIfAbsent(it, "SYSTEM") }
        lastPort().takeIf { it > 0 }?.let { quick.putIfAbsent(it, "CACHE") }
        var unpairedPort = -1
        var unpairedSource = "SYSTEM"
        var fallbackPort = -1
        var fallbackSource = "SYSTEM"
        for ((port, source) in quick) {
            when (val check = validateAdbEndpoint(port, keepAuthorized = true)) {
                is EndpointCheck.Authorized -> {
                    reportAuthorized(port, check.host, source, true)
                    return
                }
                is EndpointCheck.Unpaired -> if (unpairedPort <= 0) {
                    unpairedPort = port
                    unpairedSource = source
                }
                null -> if (fallbackPort <= 0) {
                    fallbackPort = port
                    fallbackSource = source
                }
            }
        }
        if (unpairedPort > 0) {
            reportAuthorized(unpairedPort, "127.0.0.1", unpairedSource, false)
            return
        }

        // 2.5) Fast local fallback: wireless debugging adbd always listens on a
        // loopback/LAN TCP port. /proc/net/tcp* exposes that listening port
        // even when NsdManager/mDNS callbacks are blocked by the ROM, so probe
        // the actual ADB TLS handshake directly instead of waiting on mDNS.
        val procHit = runCatching { findProcNetAdbPort(quick.keys) }.getOrNull()
        if (procHit != null) {
            val port = procHit.first
            val check = validateAdbEndpoint(port, keepAuthorized = true)
            if (check is EndpointCheck.Authorized) {
                reportAuthorized(port, check.host, "LOCAL_PORT", true)
                return
            }
            if (check is EndpointCheck.Unpaired) {
                reportAuthorized(port, "127.0.0.1", "LOCAL_PORT", false)
                return
            }
        }

        // 3) 服务进程内不再跑 mDNS：与 Stellar 原版 StarterScreen 一致，
        // mDNS 必须在前台激活页进程/主线程直接运行。这里把无结果的快速检测
        // 结果交回 UI，由 StarterViewModel 启动 AdbMdns 官方实现发现端口。
        if (fallbackPort > 0) {
            // 系统/缓存端口存在但握手没通过：像 Stellar 一样交给配对步骤，
            // 不再直接报“端口失效”把流程卡死在第一步。
            reportAuthorized(fallbackPort, "127.0.0.1", fallbackSource, false)
            return
        }
        val msg = when {
            wireless == 0 -> "无线调试未开启，请在开发者选项中开启后重试"
            else -> "未检测到可用 ADB 端口：交由激活页 Stellar mDNS 继续发现"
        }
        safeError(callback, if (wireless == 0) 2001 else 2002, msg)
    }

    /**
     * Enumerates listening TCP ports from /proc/net/tcp* and probes each one
     * with a very short Stellar ADB TLS/CNXN handshake. Returns the first
     * endpoint that answers like adbd together with its quick result
     * ("OK" = adb CNXN accepted, "AUTH" = adbd asked for key authorization).
     */
    private fun findProcNetAdbPort(skip: Set<Int>): Pair<Int, String>? {
        val ports = runCatching { StellarWireless.procNetListeningPorts() }
            .getOrDefault(emptyList())
            .asSequence()
            .filter { it in 1024..65535 && it != HOST_ADB_PORT && it !in skip }
            .distinct()
            .sortedByDescending { if (it >= 30000) 1 else 0 }
            .take(80)
            .toList()
        if (ports.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(6)
        val found = AtomicReference<Pair<Int, String>?>(null)
        try {
            val latch = CountDownLatch(ports.size)
            for (port in ports) {
                pool.execute {
                    try {
                        if (found.get() == null) {
                            val result = probeLocalAdbPort(port)
                            if (result != null) found.compareAndSet(null, port to result)
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await(2_800, TimeUnit.MILLISECONDS)
        } finally {
            pool.shutdownNow()
        }
        return found.get()
    }

    private fun probeLocalAdbPort(port: Int): String? {
        if (port !in 1..65535 || port == HOST_ADB_PORT) return null
        for (host in listOf("127.0.0.1", "::1")) {
            if (!StellarWireless.portOpen(host, port, 120)) continue
            val attempt = runCatching { AdbClient(host, port, PluginRuntime.adbKey, 350, 500) }.getOrNull()
                ?: return null
            try {
                attempt.connect(allowAuthPrompt = false)
                runCatching { attempt.close() }
                return "OK"
            } catch (e: AdbAuthRequiredException) {
                runCatching { attempt.close() }
                return "AUTH"
            } catch (_: Throwable) {
                runCatching { attempt.close() }
            }
        }
        return null
    }

    private fun doDiscoverPairingPort(callback: IAdbCallback?) {
        val port = runCatching { kotlinx.coroutines.runBlocking { StellarWireless.discoverPort(applicationContext, AdbMdns.TLS_PAIRING, 15_000) } }.getOrDefault(-1)
        if (port <= 0 || port == HOST_ADB_PORT) {
            safeError(callback, 2008, "未发现无线调试配对服务：请保持系统「使用配对码配对设备」弹窗打开，并确认已连接同一 Wi-Fi")
            return
        }
        safePortFound(callback, port, "MDNS")
        val json = JSONObject().apply {
            put("port", port); put("host", "127.0.0.1"); put("source", "MDNS"); put("framework", "stellar")
        }
        safeSuccess(callback, json.toString())
    }

    // ---- Pairing (Stellar AdbPairingClient) -----------------------------------

    private fun doPairDevice(hostRaw: String?, pairPort: Int, pairCodeRaw: String?, callback: IAdbCallback?) {
        val host = hostRaw?.trim().orEmpty().ifBlank { "127.0.0.1" }
        val code = pairCodeRaw?.trim().orEmpty()
        if (pairPort !in 1..65535 || pairPort == HOST_ADB_PORT) {
            safeError(callback, 2008, "配对端口无效，请输入系统配对弹窗中的端口")
            return
        }
        if (!code.matches(Regex("\\d{6}"))) {
            safeError(callback, 2007, "配对码必须是 6 位数字")
            return
        }
        safeProgress(callback, "PAIR", "Stellar 正在与配对服务握手…", 1, 2)
        try {
            val client = AdbPairingClient(host, pairPort, code, PluginRuntime.adbKey)
            val ok = client.start()
            if (!ok) {
                safeError(callback, 2007, "配对失败：配对码错误或配对服务已关闭")
                return
            }
            PluginRuntime.prefs.edit().putBoolean("paired", true).apply()
            safeProgress(callback, "PAIR", "配对成功，开始搜索连接服务", 2, 2)
            safeSuccess(callback, JSONObject().apply {
                put("paired", true); put("host", host); put("pairPort", pairPort); put("framework", "stellar")
            }.toString())
        } catch (e: AdbInvalidPairingCodeException) {
            safeError(callback, 2007, "配对码错误，请重新获取系统弹窗中的 6 位配对码")
        } catch (e: ConnectException) {
            safeError(callback, 2008, "配对端口错误或配对服务已关闭，请重新打开配对弹窗")
        } catch (e: SocketTimeoutException) {
            safeError(callback, 2008, "连接配对服务超时，请确认配对弹窗仍打开、配对端口正确")
        } catch (e: SSLException) {
            safeError(callback, 2007, "配对握手失败：配对码错误或配对服务已关闭")
        } catch (e: Throwable) {
            Log.w(TAG, "pairDevice failed", e)
            safeError(callback, 2007, "配对失败：${e.message ?: "未知错误"}")
        }
    }

    // ---- Connect (Stellar AdbClient) ------------------------------------------

    private sealed interface EndpointCheck {
        data class Authorized(val host: String, val uid: Int) : EndpointCheck
        data class Unpaired(val host: String) : EndpointCheck
    }

    private fun validateAdbEndpoint(port: Int, keepAuthorized: Boolean): EndpointCheck? {
        if (port !in 1..65535 || port == HOST_ADB_PORT) return null
        for (host in listOf("127.0.0.1", "::1")) {
            val attempt = AdbClient(host, port, PluginRuntime.adbKey)
            try {
                attempt.connect(allowAuthPrompt = false)
                val uid = StellarWireless.verifyUid(attempt)
                if (uid == 2000 || uid == 0) {
                    if (keepAuthorized) {
                        synchronized(PluginRuntime.stateLock) {
                            runCatching { PluginRuntime.activeClient?.close() }
                            PluginRuntime.activeClient = attempt
                            PluginRuntime.activeHost = host
                            PluginRuntime.activePort = port
                        }
                        PluginRuntime.prefs.edit()
                            .putString(KEY_LAST_HOST, host)
                            .putInt(KEY_LAST_PORT, port)
                            .apply()
                        promoteToForeground()
                    } else {
                        runCatching { attempt.close() }
                    }
                    return EndpointCheck.Authorized(host, uid)
                }
                runCatching { attempt.close() }
            } catch (e: AdbAuthRequiredException) {
                runCatching { attempt.close() }
                return EndpointCheck.Unpaired(host)
            } catch (e: Throwable) {
                runCatching { attempt.close() }
            }
        }
        return null
    }

    private fun doConnectDevice(hostRaw: String?, connectPort: Int, callback: IAdbCallback?) {
        val targetHost = hostRaw?.trim().orEmpty().ifBlank { "127.0.0.1" }
        val candidates = LinkedHashSet<Int>()
        if (connectPort in 1..65535 && connectPort != HOST_ADB_PORT) candidates.add(connectPort)
        // 端口缺失/失效时由 Stellar mDNS 自动发现 _adb-tls-connect._tcp。
        if (candidates.isEmpty()) {
            StellarWireless.systemAdbPort(applicationContext).takeIf { it in 1..65535 && it != HOST_ADB_PORT }?.let { candidates.add(it) }
            lastPort().takeIf { it > 0 }?.let { candidates.add(it) }
            runCatching { findProcNetAdbPort(candidates) }.getOrNull()?.let { candidates.add(it.first) }
            if (candidates.isEmpty()) {
                val mdnsPort = runCatching { kotlinx.coroutines.runBlocking { StellarWireless.discoverPort(applicationContext, AdbMdns.TLS_CONNECT, 3_000) } }.getOrDefault(-1)
                if (mdnsPort > 0) candidates.add(mdnsPort)
            }
        }
        if (candidates.isEmpty()) {
            safeError(callback, 2002, "未检测到可用 ADB 连接端口，请使用 Stellar 自动发现或手动输入系统无线调试页端口")
            return
        }
        var lastCode = 2006
        var lastMessage = "ADB 握手失败"
        for (port in candidates) {
            val attempt = AdbClient(targetHost, port, PluginRuntime.adbKey)
            try {
                safeProgress(callback, "CONNECT", "Stellar 正在连接 $targetHost:$port…", 1, 3)
                attempt.connect(allowAuthPrompt = false)
                val id = runCommand(attempt, "id")
                val uid = Regex("uid=(\\d+)").find(id.stdout)?.groupValues?.get(1)?.toIntOrNull()
                if (uid != 2000 && uid != 0) {
                    runCatching { attempt.close() }
                    lastCode = 2012; lastMessage = "权限不足：返回 UID ${uid ?: -1}，需要 uid=2000(shell)"; continue
                }
                val model = runCatching { runCommand(attempt, "getprop ro.product.model").stdout.trim() }
                    .getOrNull()?.takeIf { it.isNotEmpty() } ?: Build.MODEL
                synchronized(PluginRuntime.stateLock) {
                    runCatching { PluginRuntime.activeClient?.close() }
                    PluginRuntime.activeClient = attempt
                    PluginRuntime.activeHost = targetHost
                    PluginRuntime.activePort = port
                }
                PluginRuntime.prefs.edit()
                    .putString(KEY_LAST_HOST, targetHost)
                    .putInt(KEY_LAST_PORT, port)
                    .apply()
                promoteToForeground()
                safeProgress(callback, "CONNECT", "连接成功", 3, 3)
                safeSuccess(callback, JSONObject().apply {
                    put("host", targetHost); put("port", port); put("uid", uid)
                    put("level", if (uid == 0) "ROOT" else "SHELL")
                    put("deviceModel", model); put("stdout", id.stdout)
                    put("verified", true); put("framework", "stellar")
                }.toString())
                return
            } catch (e: AdbAuthRequiredException) {
                runCatching { attempt.close() }
                safeError(callback, 2010, "设备未授权：请先使用 Stellar 配对流程完成配对")
                return
            } catch (e: ConnectException) {
                runCatching { attempt.close() }
                lastCode = 2009; lastMessage = "连接端口已失效：端口 $port 拒绝连接，请在系统无线调试页查看当前连接端口"
            } catch (e: SocketTimeoutException) {
                runCatching { attempt.close() }
                lastCode = 2006; lastMessage = "ADB 握手失败：连接超时"
            } catch (e: SSLException) {
                runCatching { attempt.close() }
                lastCode = 2006; lastMessage = "ADB TLS 握手失败：${e.message ?: "请检查配对状态"}"
            } catch (e: Throwable) {
                runCatching { attempt.close() }
                Log.w(TAG, "connectDevice failed", e)
                lastCode = 2006; lastMessage = "ADB 握手失败：${e.message ?: "未知错误"}"
            }
        }
        safeError(callback, lastCode, lastMessage)
    }

    // ---- Shell command execution ---------------------------------------------

    private data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

    private fun runCommand(client: AdbClient, command: String, onLine: ((String) -> Unit)? = null): CommandResult {
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val emitter = LineEmitter(onLine)
        val exitCode = try {
            client.shellCommandV2(
                command,
                onStdout = { bytes ->
                    val text = String(bytes, Charsets.UTF_8)
                    stdout.append(text); emitter.feed(text)
                },
                onStderr = { bytes ->
                    val text = String(bytes, Charsets.UTF_8)
                    stderr.append(text); emitter.feed(text)
                },
            )
        } catch (e: AdbShellV2UnsupportedException) {
            client.shellCommand(command) { bytes ->
                val text = String(bytes, Charsets.UTF_8)
                stdout.append(text); emitter.feed(text)
            }
            AdbClient.EXIT_STATUS_UNKNOWN
        }
        emitter.flush()
        return CommandResult(exitCode, stdout.toString(), stderr.toString())
    }

    private class LineEmitter(private val listener: ((String) -> Unit)?) {
        private val buffer = StringBuilder()
        fun feed(text: String) {
            buffer.append(text)
            while (true) {
                val newline = buffer.indexOf("\n")
                if (newline < 0) break
                listener?.invoke(buffer.substring(0, newline).trimEnd('\r'))
                buffer.delete(0, newline + 1)
            }
        }
        fun flush() {
            if (buffer.isNotEmpty()) {
                listener?.invoke(buffer.toString().trimEnd('\r'))
                buffer.setLength(0)
            }
        }
    }

    private fun ensureConnectedClient(forceReconnect: Boolean = false): AdbClient? {
        if (!forceReconnect) {
            synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient }?.let { client ->
                if (StellarWireless.verifyUid(client) != null) return client
            }
        }
        val ports = LinkedHashSet<Int>()
        lastPort().takeIf { it > 0 }?.let { ports.add(it) }
        StellarWireless.systemAdbPort(applicationContext).takeIf { it in 1..65535 && it != HOST_ADB_PORT }?.let { ports.add(it) }
        if (ports.isEmpty()) {
            val mdnsPort = runCatching { kotlinx.coroutines.runBlocking { StellarWireless.discoverPort(applicationContext, AdbMdns.TLS_CONNECT, 12_000) } }.getOrDefault(-1)
            if (mdnsPort in 1..65535) ports.add(mdnsPort)
        }
        for (port in ports) {
            val check = validateAdbEndpoint(port, keepAuthorized = true)
            if (check is EndpointCheck.Authorized) {
                synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient }?.let { return it }
            }
        }
        return null
    }

    private fun doExecuteCommand(command: String?, callback: IAdbCallback?) {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) {
            safeError(callback, 2011, "命令执行失败：命令不能为空")
            return
        }
        synchronized(PluginRuntime.commandLock) {
            var client = ensureConnectedClient()
            if (client == null) {
                safeError(callback, 2010, "设备未授权或尚未连接，请先完成 Stellar 配对和连接")
                return
            }
            val started = SystemClock.elapsedRealtime()
            val firstAttempt = runCatching { runCommand(client, cmd) { line -> safeOutput(callback, line) } }
            val result = firstAttempt.getOrNull()
            if (result != null) {
                safeSuccess(callback, JSONObject().apply {
                    put("exitCode", result.exitCode); put("stdout", result.stdout)
                    put("stderr", result.stderr); put("durationMs", SystemClock.elapsedRealtime() - started)
                }.toString())
                return
            }
            val first = firstAttempt.exceptionOrNull() ?: IOException("未知错误")
            if (first !is IOException) {
                safeError(callback, 2011, "命令执行失败：${first.message ?: "未知错误"}")
                return
            }
            Log.w(TAG, "executeCommand transport error, reconnecting once", first)
            runCatching { client.close() }
            synchronized(PluginRuntime.stateLock) {
                if (PluginRuntime.activeClient === client) {
                    PluginRuntime.activeClient = null
                    PluginRuntime.activePort = -1
                }
            }
            client = ensureConnectedClient(forceReconnect = true)
            if (client == null) {
                safeError(callback, 2011, "命令执行失败：连接已断开且自动重连失败，请重新激活")
                return
            }
            val retry = runCatching { runCommand(client, cmd) { line -> safeOutput(callback, line) } }
            val retryResult = retry.getOrNull()
            if (retryResult != null) {
                safeSuccess(callback, JSONObject().apply {
                    put("exitCode", retryResult.exitCode); put("stdout", retryResult.stdout)
                    put("stderr", retryResult.stderr); put("durationMs", SystemClock.elapsedRealtime() - started)
                    put("reconnected", true)
                }.toString())
            } else {
                safeError(callback, 2011, "命令执行失败：${retry.exceptionOrNull()?.message ?: "未知错误"}")
            }
        }
    }

    private fun doExecuteRootCommand(command: String?, callback: IAdbCallback?) {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) {
            safeError(callback, 2011, "Root 命令不能为空")
            return
        }
        synchronized(PluginRuntime.commandLock) {
            val started = SystemClock.elapsedRealtime()
            val stdout = StringBuilder()
            val stderr = StringBuilder()
            val emitter = LineEmitter { line -> safeOutput(callback, line) }
            val process = try {
                ProcessBuilder("su", "-c", cmd).start()
            } catch (e: Throwable) {
                safeError(callback, 2021, "无法调用插件 Root：${e.message ?: "su 不可用"}")
                return
            }
            val outThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count <= 0) break
                            val text = String(buffer, 0, count)
                            stdout.append(text)
                            emitter.feed(text)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val errThread = Thread {
                runCatching {
                    process.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(1024)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count <= 0) break
                            val text = String(buffer, 0, count)
                            stderr.append(text)
                            emitter.feed(text)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val exit = try {
                process.waitFor()
            } catch (e: InterruptedException) {
                runCatching { process.destroy() }
                Thread.currentThread().interrupt()
                safeError(callback, 2021, "Root 命令已取消")
                return
            }
            outThread.join(500)
            errThread.join(500)
            emitter.flush()
            safeSuccess(callback, JSONObject().apply {
                put("exitCode", exit)
                put("stdout", stdout.toString())
                put("stderr", stderr.toString())
                put("durationMs", SystemClock.elapsedRealtime() - started)
                put("viaRoot", true)
                put("executor", "plugin")
            }.toString())
        }
    }

    // ---- Safe callback wrappers ---------------------------------------------

    private fun safeProgress(callback: IAdbCallback?, stage: String, message: String, current: Int, total: Int) {
        if (callback == null) return
        runCatching { callback.onProgress(stage, message, current, total) }
    }

    private fun safePortFound(callback: IAdbCallback?, port: Int, source: String) {
        if (callback == null) return
        runCatching { callback.onPortFound(port, source) }
    }

    private fun safeSuccess(callback: IAdbCallback?, json: String) {
        if (callback == null) return
        runCatching { callback.onSuccess(json) }
    }

    private fun safeError(callback: IAdbCallback?, code: Int, message: String) {
        if (callback == null) return
        runCatching { callback.onError(code, message) }
    }

    private fun safeOutput(callback: IAdbCallback?, line: String) {
        if (callback == null) return
        runCatching { callback.onOutput(line) }
    }

    companion object {
        private const val TAG = "AdbPluginService"
        private const val FG_CHANNEL = "saltfish_adb_plugin_fg"
        private const val FG_NOTIFICATION_ID = 10103
        private const val KEY_LAST_HOST = "last_connect_host"
        private const val KEY_LAST_PORT = "last_connect_port"
        private const val HOST_ADB_PORT = 5037

        const val API_VERSION = 1
        const val PLUGIN_VERSION_CODE = 10110 // 1.1.10
    }
}
