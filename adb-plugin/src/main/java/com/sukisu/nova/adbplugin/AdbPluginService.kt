package com.sukisu.nova.adbplugin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.sukisu.nova.adb.AdbAuthRequiredException
import com.sukisu.nova.adb.AdbClient
import com.sukisu.nova.adb.AdbInvalidPairingCodeException
import com.sukisu.nova.adb.AdbKeyHolder
import com.sukisu.nova.adb.AdbLocalEndpointFinder
import com.sukisu.nova.adb.AdbMdns
import com.sukisu.nova.adb.AdbMdnsObserver
import com.sukisu.nova.adb.AdbPairingClient
import com.sukisu.nova.adb.AdbShellV2UnsupportedException
import com.sukisu.nova.adb.PreferenceAdbKeyStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/**
 * 咸鱼 ADB 服务插件（com.sukisu.nova.adbplugin）。
 *
 * 运行在独立进程 :adbplugin，不提供桌面图标；Saltfish Shell 通过同名签名权限
 * com.sukisu.nova.permission.BIND_ADB_PLUGIN 绑定本 Service，再通过 AIDL 调用。
 * 所有端口发现、配对、连接和 Shell 执行都在插件内完成，返回结构化 JSON。
 */
open class AdbPluginService : Service() {
    override fun onCreate() {
        super.onCreate()
        PluginRuntime.appContext = applicationContext
        // 常驻 mDNS：不能每次检测临时新建 NsdManager 监听，否则并发发现冲突
        // 会拿不到 _adb-tls-connect._tcp 的真实连接端口。
        runCatching { AdbLocalEndpointFinder.startMdnsDiscovery(applicationContext) }
    }

    protected val binder = object : IAdbPlugin.Stub() {
        override fun getPluginVersion(): Int = PLUGIN_VERSION_CODE

        override fun getApiVersion(): Int = API_VERSION

        override fun getPluginName(): String = getString(R.string.plugin_name)

        override fun checkEnvironment(callback: IAdbCallback?) {
            runAsync { doCheckEnvironment(callback) }
        }

        override fun detectSystemPort(callback: IAdbCallback?) {
            runAsync { doDetectSystemPort(callback) }
        }

        override fun scanFixedPorts(
            ports: IntArray?,
            concurrency: Int,
            timeoutMs: Int,
            callback: IAdbCallback?,
        ) {
            val input = (ports ?: intArrayOf()).filter { it in 1..65535 && it != HOST_ADB_PORT }
            startScan(
                stage = "FIXED",
                ports = input,
                concurrency = concurrency,
                timeoutMs = timeoutMs,
                totalTimeoutMs = FIXED_TOTAL_TIMEOUT_MS,
                source = "FIXED",
                callback = callback,
                emptyCode = 2003,
                failMessage = "固定端口扫描失败：未发现可用 ADB 端口",
            )
        }

        override fun scanDynamicPorts(
            startPort: Int,
            endPort: Int,
            concurrency: Int,
            timeoutMs: Int,
            callback: IAdbCallback?,
        ) {
            val low = startPort.coerceIn(1, 65535)
            val high = endPort.coerceIn(1, 65535)
            if (low > high) {
                safeError(callback, 3001, "动态端口范围无效")
                return
            }
            // 先探测 /proc/net/tcp 中已经处于 LISTEN 的端口（若 ROM 允许读取），
            // 真机无线调试端口通常就在这里，命中后无需等整个端口段扫完。
            val listening = AdbLocalEndpointFinder.procfsListeningPorts()
                .filter { it in low..high }
            // 按要求把区间内每一个端口都纳入任务（含 5037：会真实探测，但绝不作为连接端口通过校验）。
            val ports = (listening + (low..high)).distinct()
            startScan(
                stage = "DYNAMIC",
                ports = ports,
                concurrency = concurrency,
                timeoutMs = timeoutMs,
                totalTimeoutMs = DYNAMIC_TOTAL_TIMEOUT_MS,
                source = "DYNAMIC",
                callback = callback,
                emptyCode = 2004,
                failMessage = "动态端口扫描失败：未发现可用 ADB 端口",
            )
        }

        override fun pairDevice(host: String?, pairPort: Int, pairCode: String?, callback: IAdbCallback?) {
            runAsync { doPairDevice(host, pairPort, pairCode, callback) }
        }

        override fun connectDevice(host: String?, connectPort: Int, callback: IAdbCallback?) {
            runAsync { doConnectDevice(host, connectPort, callback) }
        }

        override fun executeCommand(command: String?, callback: IAdbCallback?) {
            runAsync { doExecuteCommand(command, callback) }
        }

        override fun cancelScan() {
            PluginRuntime.currentScanCancel?.set(true)
        }

        override fun disconnect(callback: IAdbCallback?) {
            runAsync {
                synchronized(PluginRuntime.stateLock) {
                    runCatching { PluginRuntime.activeClient?.close() }
                    PluginRuntime.activeClient = null
                    PluginRuntime.activePort = -1
                }
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                safeSuccess(callback, JSONObject().put("disconnected", true).toString())
            }
        }

        override fun checkPaired(): Boolean = PluginRuntime.hasStoredKey()

        override fun resetKey(callback: IAdbCallback?) {
            runAsync {
                synchronized(PluginRuntime.stateLock) {
                    runCatching { PluginRuntime.activeClient?.close() }
                    PluginRuntime.activeClient = null
                    PluginRuntime.activeHost = "127.0.0.1"
                    PluginRuntime.activePort = -1
                }
                PluginRuntime.prefs.edit().remove("adbkey").commit()
                AdbKeyHolder.clear()
                runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                safeSuccess(callback, JSONObject().put("reset", true).toString())
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        // 保持共享运行时与已建立的 ADB 连接：配对页退出后主应用会立即重新绑定。
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
            .setContentTitle("咸鱼 ADB 服务")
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

    /**
     * 主应用连接成功后把插件进程提升为前台服务，保证 ADB 会话在后台/息屏时不被 OEM 回收。
     * Android 12+ 后台启动 FGS 可能被系统拒绝，失败时保留已绑定服务继续运行，不打断会话。
     */
    private fun promoteToForeground() {
        ensureForegroundChannel()
        runCatching {
            val intent = Intent(this, AdbPluginService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        }.onFailure { Log.w(TAG, "startForegroundService rejected", it) }
        runCatching { startAsForeground() }.onFailure { Log.w(TAG, "startAsForeground failed", it) }
    }

    private fun runAsync(block: () -> Unit) {
        runCatching { PluginRuntime.executor.execute { runCatching(block).onFailure { Log.w(TAG, "plugin task failed", it) } } }
    }

    // ---- Environment / system port -----------------------------------------

    private fun wirelessSetting(): Int? {
        val resolver = contentResolver
        val global = runCatching { Settings.Global.getString(resolver, "adb_wifi_enabled") }.getOrNull()
        parseWirelessDebugSetting(global)?.let { return it }
        val secure = runCatching { Settings.Secure.getString(resolver, "adb_wifi_enabled") }.getOrNull()
        return parseWirelessDebugSetting(secure)
    }

    private fun parseWirelessDebugSetting(raw: String?): Int? = when (raw?.trim()?.lowercase()) {
        "1", "true", "yes", "on", "enabled" -> 1
        "0", "false", "no", "off", "disabled" -> 0
        else -> null
    }

    private fun doCheckEnvironment(callback: IAdbCallback?) {
        val wireless = wirelessSetting()
        val systemPorts = AdbLocalEndpointFinder.systemReportedPorts(this)
        val mdnsPorts = AdbLocalEndpointFinder.awaitMdnsPorts(this, 1500)
        // 不把系统隐藏开关的单个 0 值当作绝对结论：有些 ROM 会在无线调试真正开启时
        // 仍返回 0 或读不到字段。只有“系统明确为 0 且系统端口和 mDNS 都没有发现服务”
        // 才判定无线调试未开启，避免把已开启误报成没开。
        if (wireless == 0 && systemPorts.isEmpty() && mdnsPorts.isEmpty()) {
            safeError(
                callback,
                2001,
                "请在开发者选项中开启无线调试，然后重新配对。开启时如弹出网络信任提示，请勾选「始终允许在此网络上调试」。",
            )
            return
        }
        val lastPort = PluginRuntime.prefs.getInt(KEY_LAST_PORT, -1)
        val enabled = wireless == 1 || systemPorts.isNotEmpty() || mdnsPorts.isNotEmpty()
        val json = JSONObject().apply {
            put("wirelessEnabled", enabled)
            put("systemReported", wireless != null)
            put("systemPorts", JSONArray(systemPorts))
            put("mdnsPorts", JSONArray(mdnsPorts))
            put("lastPort", lastPort)
            put("host", "127.0.0.1")
        }
        safeSuccess(callback, json.toString())
    }

    private fun doDetectSystemPort(callback: IAdbCallback?) {
        // 已有经过 uid=2000 验证的活跃连接时直接返回它，不再重复 TLS 握手。
        val existing = synchronized(PluginRuntime.stateLock) {
            PluginRuntime.activeClient?.let { Triple(it, PluginRuntime.activeHost, PluginRuntime.activePort) }
        }
        if (existing != null && existing.third in 1..65535 && existing.third != HOST_ADB_PORT) {
            val (client, host, port) = existing
            val id = runCatching { runCommandLocked(client, "id") }.getOrNull()
            val uid = Regex("uid=(\\d+)").find(id?.stdout.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            if (uid == 2000) {
                promoteToForeground()
                safePortFound(callback, port, "ACTIVE")
                val json = JSONObject().apply {
                    put("port", port)
                    put("host", host)
                    put("source", "ACTIVE")
                    put("needsPairing", false)
                    put("verified", true)
                    put("ports", JSONArray(listOf(port)))
                    put("hosts", JSONArray(listOf(host)))
                }
                safeSuccess(callback, json.toString())
                return
            }
            runCatching { client.close() }
            synchronized(PluginRuntime.stateLock) {
                if (PluginRuntime.activeClient === client) {
                    PluginRuntime.activeClient = null
                    PluginRuntime.activePort = -1
                }
            }
        }
        val wireless = wirelessSetting()
        val candidates = LinkedHashMap<Int, String>()
        // mDNS 真实连接端口优先；系统 Settings/属性可能是过期缓存或配对端口。
        AdbLocalEndpointFinder.awaitMdnsPorts(this, 2200).forEach { candidates.putIfAbsent(it, "SYSTEM") }
        AdbLocalEndpointFinder.systemReportedPorts(this).forEach { candidates.putIfAbsent(it, "SYSTEM") }
        val lastPort = PluginRuntime.prefs.getInt(KEY_LAST_PORT, -1)
        if (lastPort in 1..65535 && lastPort != HOST_ADB_PORT) {
            candidates.putIfAbsent(lastPort, "CACHE")
        }
        // 有界读取系统 LISTEN 端口作为兜底候选，排除 5037 与非无线调试端口段。
        AdbLocalEndpointFinder.procfsListeningPorts()
            .filter { it in 30000..65535 && it != HOST_ADB_PORT }
            .take(16)
            .forEach { candidates.putIfAbsent(it, "PROC") }
        val authorized = ArrayList<Triple<Int, String, String>>()
        val unpaired = ArrayList<Triple<Int, String, String>>()
        for ((port, source) in candidates) {
            // 必须完整走一次 ADB 连接握手（含 TLS、AUTH/CNXN）并验证 uid=2000，
            // 不能再只做浅层 probe：否则会把“能连上 TLS 但不是可用连接端口”的
            // 过期端口误报成系统端口，后续连接必然握手失败。
            val check = validateAdbEndpoint(port, keepAuthorized = true) ?: continue
            val item = Triple(port, source, check.host)
            if (check.authorized) authorized.add(item) else unpaired.add(item)
        }
        val verified = authorized + unpaired
        if (verified.isEmpty()) {
            if (wireless == 0) {
                safeError(callback, 2001, "无线调试未开启，请在开发者选项中开启后重试")
            } else if (candidates.isNotEmpty()) {
                safeError(callback, 2013, "连接端口已失效或密钥未授权：请在系统无线调试页查看当前连接端口后重新配对或手动输入")
            } else {
                safeError(callback, 2002, "未检测到可用的系统 ADB 端口：请确认已开启无线调试并连接同一 Wi-Fi")
            }
            return
        }
        val chosen = verified.first()
        safePortFound(callback, chosen.first, chosen.second)
        val json = JSONObject().apply {
            put("port", chosen.first)
            put("host", chosen.third)
            put("source", chosen.second)
            put("needsPairing", authorized.isEmpty())
            put("ports", JSONArray(verified.map { it.first }))
            put("hosts", JSONArray(verified.map { it.third }))
        }
        safeSuccess(callback, json.toString())
    }

    // ---- Scanning -----------------------------------------------------------

    private fun startScan(
        stage: String,
        ports: List<Int>,
        concurrency: Int,
        timeoutMs: Int,
        totalTimeoutMs: Long,
        source: String,
        callback: IAdbCallback?,
        emptyCode: Int,
        failMessage: String,
    ) {
        if (ports.isEmpty()) {
            safeError(callback, emptyCode, "没有可扫描的端口")
            return
        }
        val cancel = AtomicBoolean(false)
        // 只允许一个扫描在跑：新扫描开始前取消旧扫描，避免旧线程占用并发/回调。
        PluginRuntime.currentScanCancel?.set(true)
        PluginRuntime.currentScanCancel = cancel
        runAsync {
            val workers = concurrency.coerceIn(1, 128).coerceAtMost(ports.size)
            val perPortTimeout = timeoutMs.coerceIn(120, 800)
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalTimeoutMs)
            val nextIndex = AtomicInteger(0)
            val checked = AtomicInteger(0)
            val found = AtomicReference<Pair<Int, String>?>(null)
            val lastProgressAt = AtomicLong(0L)
            val total = ports.size
            val pool = Executors.newFixedThreadPool(workers) { runnable ->
                Thread(runnable, "adb-plugin-scan-$stage").apply { isDaemon = true }
            }
            val latch = CountDownLatch(workers)
            val scanMessage = if (stage == "FIXED") "正在检测常用 ADB 端口" else "正在扫描端口 1-30000"
            safeProgress(callback, stage, scanMessage, 0, total)
            repeat(workers) {
                pool.execute {
                    try {
                        while (found.get() == null && !cancel.get() && System.nanoTime() < deadline) {
                            val index = nextIndex.getAndIncrement()
                            if (index >= total) break
                            val port = ports[index]
                            val progress = checked.incrementAndGet()
                            val now = SystemClock.elapsedRealtime()
                            if (progress == total || now - lastProgressAt.get() >= 180L) {
                                if (lastProgressAt.compareAndSet(lastProgressAt.get(), now) || progress == total) {
                                    val currentMessage = if (stage == "DYNAMIC") {
                                        "正在扫描端口 1-30000，进度 $progress/$total"
                                    } else {
                                        scanMessage
                                    }
                                    safeProgress(callback, stage, currentMessage, progress, total)
                                }
                            }
                            if (isTcpOpenAnyHost(port, perPortTimeout)) {
                                val host = verifyAdbPort(port, perPortTimeout)
                                if (host != null && found.compareAndSet(null, port to host)) {
                                    safePortFound(callback, port, source)
                                    break
                                }
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await(totalTimeoutMs + 1500L, TimeUnit.MILLISECONDS)
            pool.shutdownNow()
            if (cancel.get() && found.get() == null) {
                safeError(callback, 2013, "扫描已取消")
                return@runAsync
            }
            val hit = found.get()
            if (hit != null) {
                val json = JSONObject().apply {
                    put("port", hit.first)
                    put("host", hit.second)
                    put("source", source)
                    put("verified", true)
                }
                safeSuccess(callback, json.toString())
            } else {
                safeError(callback, emptyCode, failMessage)
            }
        }
    }

    // ---- Pair / connect / shell ---------------------------------------------

    private fun doPairDevice(host: String?, pairPort: Int, pairCode: String?, callback: IAdbCallback?) {
        val code = pairCode?.trim().orEmpty()
        if (!code.matches(Regex("\\d{6}"))) {
            safeError(callback, 2007, "配对码错误：请输入系统显示的 6 位配对码")
            return
        }
        if (pairPort !in 1..65535 || pairPort == HOST_ADB_PORT) {
            safeError(callback, 2008, "配对端口错误：配对端口不是 5037，请填写系统配对弹窗显示的端口")
            return
        }
        val targetHost = host?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"
        safeProgress(callback, "PAIR", "正在与系统配对服务配对…", 0, 1)
        val client = AdbPairingClient(targetHost, pairPort, code, PluginRuntime.adbKey)
        try {
            val ok = client.start()
            if (!ok) {
                safeError(callback, 2007, "配对码错误或配对服务已关闭，请重新打开配对弹窗")
                return
            }
            val json = JSONObject().apply {
                put("paired", true)
                put("host", targetHost)
                put("pairPort", pairPort)
            }
            safeSuccess(callback, json.toString())
        } catch (e: AdbInvalidPairingCodeException) {
            safeError(callback, 2007, "配对码错误，请重新获取 6 位配对码")
        } catch (e: ConnectException) {
            safeError(callback, 2008, "配对端口错误或配对服务未开启")
        } catch (e: SocketTimeoutException) {
            safeError(callback, 2008, "连接配对服务超时，请确认配对弹窗仍打开、配对端口正确")
        } catch (e: SSLException) {
            safeError(callback, 2007, "配对握手失败：配对码错误或配对服务已关闭")
        } catch (e: Throwable) {
            Log.w(TAG, "pairDevice failed", e)
            safeError(callback, 3001, "配对失败：${e.message ?: "未知错误"}")
        } finally {
            runCatching { client.close() }
        }
    }

    private fun doConnectDevice(host: String?, connectPort: Int, callback: IAdbCallback?) {
        if (connectPort !in 1..65535 || connectPort == HOST_ADB_PORT) {
            safeError(callback, 2009, "连接端口错误：请填写系统无线调试页显示的连接端口，不是 5037")
            return
        }
        val requestedHost = host?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"

        // 端口检测/扫描阶段已完整握手成功并保留活跃连接时，直接复用并验证，
        // 不再二次 TLS 握手（真机上二次握手正是“检测成功但连接握手失败”的来源）。
        val existing = synchronized(PluginRuntime.stateLock) {
            if (PluginRuntime.activeClient != null && PluginRuntime.activePort == connectPort) PluginRuntime.activeClient else null
        }
        if (existing != null) {
            val reused = try {
                val id = runCommandLocked(existing, "id")
                val uid = Regex("uid=(\\d+)").find(id.stdout)?.groupValues?.get(1)?.toIntOrNull()
                if (uid == 2000) {
                    val model = runCatching { runCommandLocked(existing, "getprop ro.product.model").stdout.trim() }
                        .getOrNull()?.takeIf { it.isNotEmpty() } ?: Build.MODEL
                    promoteToForeground()
                    safeProgress(callback, "CONNECT", "ADB 协议握手成功，正在验证 Shell 权限…", 1, 3)
                    safePortFound(callback, connectPort, "SYSTEM")
                    val json = JSONObject().apply {
                        put("host", requestedHost)
                        put("port", connectPort)
                        put("uid", uid)
                        put("level", "SHELL")
                        put("deviceModel", model)
                        put("stdout", id.stdout)
                        put("verified", true)
                    }
                    safeSuccess(callback, json.toString())
                    return
                }
                runCatching { existing.close() }
                synchronized(PluginRuntime.stateLock) {
                    if (PluginRuntime.activeClient === existing) {
                        PluginRuntime.activeClient = null
                        PluginRuntime.activePort = -1
                    }
                }
                null
            } catch (e: Throwable) {
                runCatching { existing.close() }
                synchronized(PluginRuntime.stateLock) {
                    if (PluginRuntime.activeClient === existing) {
                        PluginRuntime.activeClient = null
                        PluginRuntime.activePort = -1
                    }
                }
                Log.w(TAG, "reuse active connection failed, reconnecting", e)
                null
            }
            if (reused != null) return
        }

        val hostCandidates = LinkedHashSet<String>().apply {
            add(requestedHost)
            add("127.0.0.1")
            add("::1")
            addAll(localInterfaceHosts().take(2))
        }
        safeProgress(callback, "CONNECT", "正在连接 ADB 服务…", 0, 3)
        var client: AdbClient? = null
        var workingHost = requestedHost
        var lastCode = 2006
        var lastMessage = "ADB 握手失败"
        // adbd 在刚完成一次探测/授权后可能短暂关闭新连接，重试一轮可避免偶发握手失败。
        for (round in 0 until 2) {
            for (candidate in hostCandidates) {
                val attempt = AdbClient(candidate, connectPort, PluginRuntime.adbKey)
                try {
                    attempt.connect(allowAuthPrompt = false)
                    client = attempt
                    workingHost = candidate
                    break
                } catch (e: AdbAuthRequiredException) {
                    runCatching { attempt.close() }
                    safeError(callback, 2010, "设备未授权：请先在本页使用配对码完成配对")
                    return
                } catch (e: ConnectException) {
                    runCatching { attempt.close() }
                    lastCode = 2009
                    lastMessage = "连接端口已失效：端口 $connectPort 拒绝连接，请在系统无线调试页查看当前连接端口"
                } catch (e: SocketTimeoutException) {
                    runCatching { attempt.close() }
                    lastCode = 2006
                    lastMessage = "ADB 握手失败：连接超时"
                } catch (e: SSLException) {
                    runCatching { attempt.close() }
                    lastCode = 2006
                    lastMessage = "ADB 握手失败：TLS 握手失败"
                } catch (e: Throwable) {
                    runCatching { attempt.close() }
                    lastCode = 2006
                    lastMessage = "ADB 握手失败：${e.message ?: "未知错误"}"
                }
            }
            if (client != null) break
            runCatching { Thread.sleep(160L) }
        }
        val connected = client
        if (connected == null) {
            safeError(callback, lastCode, lastMessage)
            return
        }
        val targetHost = workingHost
        try {
            safeProgress(callback, "CONNECT", "ADB 协议握手成功，正在验证 Shell 权限…", 1, 3)
            val id = runCommandLocked(connected, "id")
            val uid = Regex("uid=(\\d+)").find(id.stdout)?.groupValues?.get(1)?.toIntOrNull()
            if (uid == null) {
                runCatching { connected.close() }
                safeError(callback, 2011, "命令执行失败：无法获取 UID")
                return
            }
            if (uid != 2000) {
                runCatching { connected.close() }
                safeError(callback, 2012, "权限不足：返回 UID $uid，需要 uid=2000(shell)")
                return
            }
            val model = runCatching {
                runCommandLocked(connected, "getprop ro.product.model").stdout.trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: Build.MODEL

            synchronized(PluginRuntime.stateLock) {
                runCatching { PluginRuntime.activeClient?.close() }
                PluginRuntime.activeClient = connected
                PluginRuntime.activeHost = targetHost
                PluginRuntime.activePort = connectPort
            }
            PluginRuntime.prefs.edit()
                .putString(KEY_LAST_HOST, targetHost)
                .putInt(KEY_LAST_PORT, connectPort)
                .apply()
            promoteToForeground()
            safeProgress(callback, "CONNECT", "连接成功", 3, 3)
            val json = JSONObject().apply {
                put("host", targetHost)
                put("port", connectPort)
                put("uid", uid)
                put("level", "SHELL")
                put("deviceModel", model)
                put("stdout", id.stdout)
                put("verified", true)
            }
            safeSuccess(callback, json.toString())
        } catch (e: Throwable) {
            runCatching { connected.close() }
            Log.w(TAG, "connectDevice failed", e)
            safeError(callback, 2006, "ADB 握手失败：${e.message ?: "未知错误"}")
        }
    }

    private fun isTransportError(error: Throwable): Boolean = error is IOException

    private fun doExecuteCommand(command: String?, callback: IAdbCallback?) {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) {
            safeError(callback, 2011, "命令执行失败：命令不能为空")
            return
        }
        synchronized(PluginRuntime.commandLock) {
            var client = ensureConnectedClient()
            if (client == null) {
                safeError(callback, 2010, "设备未授权或尚未连接，请先完成配对和连接")
                return
            }
            val started = SystemClock.elapsedRealtime()
            val firstAttempt = runCatching { runCommandLocked(client, cmd) { line -> safeOutput(callback, line) } }
            val result = firstAttempt.getOrNull()
            if (result != null) {
                val json = JSONObject().apply {
                    put("exitCode", result.exitCode)
                    put("stdout", result.stdout)
                    put("stderr", result.stderr)
                    put("durationMs", SystemClock.elapsedRealtime() - started)
                }
                safeSuccess(callback, json.toString())
                return
            }
            val first = firstAttempt.exceptionOrNull() ?: IOException("未知错误")
            // 业务失败（参数/解析等非 IO 异常）绝不销毁已经验证的 ADB 会话。
            if (!isTransportError(first)) {
                Log.w(TAG, "executeCommand business failure, keeping session", first)
                safeError(callback, 2011, "命令执行失败：${first.message ?: "未知错误"}")
                return
            }
            Log.w(TAG, "executeCommand transport error, reconnecting once", first)
            runCatching { client?.close() }
            synchronized(PluginRuntime.stateLock) {
                if (PluginRuntime.activeClient === client) {
                    PluginRuntime.activeClient = null
                    PluginRuntime.activePort = -1
                }
            }
            // 传输层中断（进程被回收/ADB 空闲断开）时用上次端口或 mDNS 端口自动重连并重试一次。
            client = ensureConnectedClient(forceReconnect = true)
            if (client == null) {
                safeError(callback, 2011, "命令执行失败：连接已断开且自动重连失败，请重新激活")
                return
            }
            val retry = runCatching { runCommandLocked(client, cmd) { line -> safeOutput(callback, line) } }
            val retryResult = retry.getOrNull()
            if (retryResult != null) {
                val json = JSONObject().apply {
                    put("exitCode", retryResult.exitCode)
                    put("stdout", retryResult.stdout)
                    put("stderr", retryResult.stderr)
                    put("durationMs", SystemClock.elapsedRealtime() - started)
                    put("reconnected", true)
                }
                safeSuccess(callback, json.toString())
            } else {
                val second = retry.exceptionOrNull() ?: IOException("未知错误")
                Log.w(TAG, "executeCommand retry failed", second)
                safeError(callback, 2011, "命令执行失败：${second.message ?: "未知错误"}")
            }
        }
    }

    /** 活跃连接不存在或被系统回收后，按上次连接端口 / mDNS / 系统端口自动恢复。 */
    private fun ensureConnectedClient(forceReconnect: Boolean = false): AdbClient? {
        if (!forceReconnect) {
            synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient }?.let { return it }
        }
        val ports = LinkedHashSet<Int>()
        val prefs = PluginRuntime.prefs
        val lastPort = prefs.getInt(KEY_LAST_PORT, -1)
        if (lastPort in 1..65535 && lastPort != HOST_ADB_PORT) ports.add(lastPort)
        AdbLocalEndpointFinder.cachedMdnsPorts().forEach { if (it != HOST_ADB_PORT) ports.add(it) }
        if (ports.isEmpty()) {
            AdbLocalEndpointFinder.awaitMdnsPorts(this, 1000).forEach { if (it != HOST_ADB_PORT) ports.add(it) }
        }
        AdbLocalEndpointFinder.systemReportedPorts(this).forEach { if (it != HOST_ADB_PORT) ports.add(it) }
        for (port in ports) {
            val check = validateAdbEndpoint(port, keepAuthorized = true) ?: continue
            if (check.authorized) {
                synchronized(PluginRuntime.stateLock) { PluginRuntime.activeClient }?.let { return it }
            }
        }
        return null
    }

    private data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

    private fun runCommandLocked(client: AdbClient, command: String, onLine: ((String) -> Unit)? = null): CommandResult =
        synchronized(PluginRuntime.commandLock) { runCommand(client, command, onLine) }

    private fun runCommand(client: AdbClient, command: String, onLine: ((String) -> Unit)? = null): CommandResult {
        val stdout = StringBuilder()
        val stderr = StringBuilder()
        val emitter = LineEmitter(onLine)
        val exitCode = try {
            client.shellCommandV2(
                command,
                onStdout = { bytes ->
                    val text = String(bytes, Charsets.UTF_8)
                    stdout.append(text)
                    emitter.feed(text)
                },
                onStderr = { bytes ->
                    val text = String(bytes, Charsets.UTF_8)
                    stderr.append(text)
                    emitter.feed(text)
                },
            )
        } catch (e: AdbShellV2UnsupportedException) {
            client.shellCommand(command) { bytes ->
                val text = String(bytes, Charsets.UTF_8)
                stdout.append(text)
                emitter.feed(text)
            }
            EXIT_STATUS_UNKNOWN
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
                val line = buffer.substring(0, newline).trimEnd('\r')
                buffer.delete(0, newline + 1)
                listener?.invoke(line)
            }
        }

        fun flush() {
            if (buffer.isNotEmpty()) {
                listener?.invoke(buffer.toString().trimEnd('\r'))
                buffer.setLength(0)
            }
        }
    }

    // ---- ADB probing helpers ------------------------------------------------

    private data class AdbEndpointCheck(val host: String, val authorized: Boolean)

    /**
     * 完整 ADB 连接校验：TLS 握手 + AUTH/CNXN，并在授权后执行 id 验证 uid=2000。
     * keepAuthorized=true 时会保留已授权连接供 connectDevice 直接复用；
     * 未配对但确认是真实连接端口时返回 authorized=false（随后由配对面板处理）。
     */
    private fun validateAdbEndpoint(port: Int, keepAuthorized: Boolean): AdbEndpointCheck? {
        if (port !in 1..65535 || port == HOST_ADB_PORT) return null
        val hosts = LinkedHashSet<String>().apply {
            add("127.0.0.1")
            add("::1")
            addAll(localInterfaceHosts().take(1))
        }
        for (host in hosts) {
            val attempt = AdbClient(host, port, PluginRuntime.adbKey)
            try {
                attempt.connect(allowAuthPrompt = false)
                val id = runCatching { runCommandLocked(attempt, "id") }
                val uid = Regex("uid=(\\d+)").find(id.getOrNull()?.stdout.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                if (uid == 2000) {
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
                        return AdbEndpointCheck(host, true)
                    }
                    runCatching { attempt.close() }
                    return AdbEndpointCheck(host, true)
                }
                runCatching { attempt.close() }
            } catch (e: AdbAuthRequiredException) {
                runCatching { attempt.close() }
                return AdbEndpointCheck(host, false)
            } catch (e: Throwable) {
                runCatching { attempt.close() }
            }
        }
        return null
    }

    private fun verifyAdbPort(port: Int, timeoutMs: Int): String? =
        validateAdbEndpoint(port, keepAuthorized = true)?.host

    private fun isTcpOpenAnyHost(port: Int, timeoutMs: Int): Boolean {
        // 只探测本机回环：无线 ADB 一定监听回环，避免对每个关闭端口遍历网卡地址
        // 造成 200ms×N 的超时拖慢，35k 动态端口才可能在几秒内扫完。
        if (isTcpOpen("127.0.0.1", port, timeoutMs)) return true
        return isTcpOpen("::1", port, timeoutMs)
    }

    private fun isTcpOpen(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    private fun localInterfaceHosts(): List<String> = runCatching {
        val result = ArrayList<String>()
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { nif ->
            if (!nif.isUp || nif.isLoopback) return@forEach
            nif.inetAddresses.toList().forEach { address ->
                if (address.isLoopbackAddress || address.isAnyLocalAddress || address.isMulticastAddress) return@forEach
                val host = address.hostAddress?.substringBefore('%')?.trim().orEmpty()
                if (host.isNotEmpty()) result.add(host)
            }
        }
        result.distinct()
    }.getOrDefault(emptyList())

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
        private const val PREFS_NAME = "adb_plugin_keys"
        private const val KEY_LAST_HOST = "last_connect_host"
        private const val KEY_LAST_PORT = "last_connect_port"
        private const val HOST_ADB_PORT = 5037
        private const val FIXED_TOTAL_TIMEOUT_MS = 12_000L
        private const val DYNAMIC_TOTAL_TIMEOUT_MS = 45_000L
        private const val EXIT_STATUS_UNKNOWN = -1

        const val API_VERSION = 1
        const val PLUGIN_VERSION_CODE = 10105 // 1.1.5
    }
}