package com.sukisu.nova.adb

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds the local adbd TLS connect endpoint.
 *
 * The real YHL (月虹) workflow is used as the primary path:
 * `NsdManager.discoverServices("_adb-tls-connect._tcp")` + `resolveService()`.
 * Unlike the previous attempt, discovery is kept alive across retries so a
 * transient NsdManager start failure or a slow first resolve cannot poison the
 * next attempt; every resolved port is still verified with a real ADB
 * handshake before being accepted.
 *
 * In parallel with mDNS we probe system/default/procfs ports immediately and
 * sweep the kernel ephemeral range on loopback and local interface addresses.
 * Whichever path finds a verified port first wins, so working wireless
 * debugging is detected in about a second instead of waiting for every
 * fallback to finish.
 */
object AdbLocalEndpointFinder {
    private const val TAG = "AdbEndpointFinder"
    private const val MDNS_WAIT_MS = 4_000L
    private const val OVERALL_WAIT_MS = 5_000L
    private const val DEFAULT_SCAN_LOW = 32768
    private const val DEFAULT_SCAN_HIGH = 60999
    private const val QUICK_CONNECT_TIMEOUT_MS = 110
    private const val ADB_PROBE_READ_TIMEOUT_MS = 700
    private const val PROBE_CONNECT_TIMEOUT_MS = 90
    private const val SCAN_BATCH_SIZE = 256
    private const val SCAN_BATCH_WAIT_MS = 80L

    data class Endpoint(val host: String, val port: Int) {
        override fun toString(): String = "$host:$port"
    }

    /**
     * Parse the wireless-debugging toggle. Returns 1 for on, 0 for off, and
     * null when the OEM hides it from third-party apps (missing value must not
     * be mistaken for "off").
     */
    fun parseWirelessDebugSetting(raw: String?): Int? = when (raw?.trim()?.lowercase()) {
        "1", "true", "yes", "on", "enabled" -> 1
        "0", "false", "no", "off", "disabled" -> 0
        else -> null
    }

    fun wirelessDebugSetting(context: Context): Int? {
        val resolver = context.contentResolver
        val globalRaw = runCatching {
            Settings.Global.getString(resolver, "adb_wifi_enabled")
        }.getOrNull()
        parseWirelessDebugSetting(globalRaw)?.let { return it }
        val secureRaw = runCatching {
            Settings.Secure.getString(resolver, "adb_wifi_enabled")
        }.getOrNull()
        parseWirelessDebugSetting(secureRaw)?.let { return it }
        return null
    }

    /**
     * True when the toggle says on or a live system-reported ADB port exists.
     * A hidden/unknown toggle returns false here; callers that need to show UI
     * must use [wirelessDebugSetting] so they can distinguish off from unknown.
     */
    fun isWirelessDebuggingEnabled(context: Context): Boolean =
        wirelessDebugSetting(context) == 1 || systemReportedPorts(context).isNotEmpty()

    // ---- Persistent YHL-style mDNS listener ---------------------------------

    private val mdnsLock = Any()
    private var connectMdns: AdbMdns? = null
    private val mdnsPorts = LinkedHashMap<Int, Long>()
    private val mdnsWaiters = CopyOnWriteArrayList<(Int) -> Unit>()

    @Volatile
    private var mdnsLastError = 0

    fun startMdnsDiscovery(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appContext = context.applicationContext
        synchronized(mdnsLock) {
            if (connectMdns != null) return
            mdnsLastError = 0
            val observer = AdbMdnsObserver<AdbMdns.ServiceEndpoint> { endpoint ->
                when {
                    endpoint.port > 0 -> {
                        synchronized(mdnsLock) {
                            mdnsPorts[endpoint.port] = SystemClock.elapsedRealtime()
                        }
                        mdnsWaiters.forEach { it(endpoint.port) }
                    }
                    endpoint.port < -1 -> mdnsLastError = endpoint.port
                }
            }
            connectMdns = AdbMdns(appContext, AdbMdns.TLS_CONNECT, observer).also { it.start() }
        }
    }

    fun stopMdnsDiscovery() {
        val mdns = synchronized(mdnsLock) {
            val current = connectMdns
            connectMdns = null
            mdnsPorts.clear()
            mdnsWaiters.clear()
            current
        }
        runCatching { mdns?.stop() }
    }

    fun lastMdnsError(): Int = mdnsLastError

    /** 最近一次发现（默认 5 分钟内）的 mDNS 连接端口，供系统端口检测复用。 */
    fun cachedMdnsPorts(maxAgeMs: Long = 300_000L): List<Int> {
        val now = SystemClock.elapsedRealtime()
        return synchronized(mdnsLock) {
            mdnsPorts.entries
                .filter { now - it.value <= maxAgeMs && it.key in 1..65535 && it.key != 5037 }
                .sortedByDescending { it.value }
                .map { it.key }
        }
    }

    /**
     * 启动/复用常驻 mDNS 监听并等待端口出现。不能每次新建 NsdManager 监听，
     * 否则系统会拒绝并发发现导致端口永远扫不出来。
     */
    fun awaitMdnsPorts(context: Context, timeoutMs: Long, maxAgeMs: Long = 300_000L): List<Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        startMdnsDiscovery(context)
        val startedAt = SystemClock.elapsedRealtime()
        val deadline = startedAt + timeoutMs.coerceIn(150L, 5_000L)
        while (SystemClock.elapsedRealtime() < deadline) {
            val ports = cachedMdnsPorts(maxAgeMs)
            if (ports.isNotEmpty() && SystemClock.elapsedRealtime() - startedAt >= 500L) return ports
            runCatching { Thread.sleep(60L) }
        }
        return cachedMdnsPorts(maxAgeMs)
    }

    private suspend fun awaitMdnsEndpoint(
        context: Context,
        key: AdbKey,
        timeoutMs: Long,
    ): Endpoint? = withTimeoutOrNull(timeoutMs) {
        startMdnsDiscovery(context)
        val waiter = Channel<Int>(Channel.UNLIMITED)
        val callback: (Int) -> Unit = { port -> waiter.trySend(port) }
        mdnsWaiters.add(callback)
        try {
            // Replay ports already found by the persistent listener so a retry
            // does not have to wait for another mDNS announcement.
            val cached = synchronized(mdnsLock) { mdnsPorts.keys.toList() }
            cached.forEach { waiter.trySend(it) }
            val probed = HashSet<Int>()
            while (true) {
                val port = waiter.receive()
                if (port !in 1..65535 || !probed.add(port)) continue
                val host = probeLocalPort(
                    port = port,
                    key = key,
                    includeInterfaceHosts = true,
                    connectTimeoutMs = QUICK_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = ADB_PROBE_READ_TIMEOUT_MS,
                )
                if (host != null) return@withTimeoutOrNull Endpoint(host, port)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        } finally {
            mdnsWaiters.remove(callback)
            waiter.close()
        }
    }

    /**
     * 月虹同款顺序：mDNS 常驻发现 + 系统/默认端口快速探测 + 本地端口扫描兜底，
     * 三路并发，谁先通过真实 ADB 握手谁先返回。
     */
    suspend fun findWirelessConnectEndpoint(context: Context, key: AdbKey): Endpoint? =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) startMdnsDiscovery(appContext)
            coroutineScope {
                val found = Channel<Endpoint>(1)
                val quickJob = launch {
                    probeQuickCandidates(appContext, key)?.let { found.trySend(it) }
                }
                val scanJob = launch {
                    val self = coroutineContext[Job]
                    scanLocalEndpoints(appContext, key) { self?.isActive == false }
                        ?.let { found.trySend(it) }
                }
                val mdnsJob = launch {
                    awaitMdnsEndpoint(appContext, key, MDNS_WAIT_MS)?.let { found.trySend(it) }
                }
                try {
                    withTimeoutOrNull(OVERALL_WAIT_MS) { found.receive() }
                } finally {
                    quickJob.cancel()
                    scanJob.cancel()
                    mdnsJob.cancel()
                    found.close()
                }
            }
        }

    suspend fun findWirelessConnectPort(context: Context, key: AdbKey): Int? =
        findWirelessConnectEndpoint(context, key)?.port

    /** Verify a port the user copied from the system Wireless debugging page. */
    suspend fun findWirelessConnectEndpointAtPort(
        context: Context,
        port: Int,
        key: AdbKey,
    ): Endpoint? = withContext(Dispatchers.IO) {
        if (port !in 1..65535) return@withContext null
        val host = probeLocalPort(
            port = port,
            key = key,
            includeInterfaceHosts = true,
            connectTimeoutMs = 600,
            readTimeoutMs = 1_200,
        ) ?: return@withContext null
        Endpoint(host, port)
    }

    /** 单独一步检查固定/已知端口是否可用，供启动页的「检查固定端口」步骤调用。 */
    suspend fun findWirelessConnectEndpointOnFixedPorts(context: Context, key: AdbKey): Endpoint? =
        withContext(Dispatchers.IO) {
            probeQuickCandidates(context.applicationContext, key)
        }

    private suspend fun probeQuickCandidates(context: Context, key: AdbKey): Endpoint? {
        val candidates = linkedSetOf<Int>()
        candidates += systemReportedPorts(context)
        candidates += DEFAULT_ADB_PORTS
        candidates += procfsListeningPorts().filter { it == 5555 || it in 30000..65535 }
        for (port in candidates) {
            currentCoroutineContext().ensureActive()
            if (port !in 1..65535) continue
            val host = probeLocalPort(
                port = port,
                key = key,
                includeInterfaceHosts = true,
                connectTimeoutMs = QUICK_CONNECT_TIMEOUT_MS,
                readTimeoutMs = ADB_PROBE_READ_TIMEOUT_MS,
            )
            if (host != null) return Endpoint(host, port)
        }
        return null
    }

    private suspend fun scanLocalEndpoints(
        context: Context,
        key: AdbKey,
        shouldCancel: () -> Boolean,
    ): Endpoint? {
        val range = ephemeralPortRange() ?: (DEFAULT_SCAN_LOW..DEFAULT_SCAN_HIGH)
        val hosts = LinkedHashSet<String>()
        hosts += loopbackHosts()
        hosts += localInterfaceHosts().take(4)
        for (host in hosts) {
            if (shouldCancel()) return null
            val openPorts = scanEphemeralPortsOn(host, range, shouldCancel = shouldCancel)
            for (port in openPorts) {
                if (shouldCancel()) return null
                val verified = probeLocalPort(
                    port = port,
                    key = key,
                    includeInterfaceHosts = false,
                    connectTimeoutMs = QUICK_CONNECT_TIMEOUT_MS,
                    readTimeoutMs = ADB_PROBE_READ_TIMEOUT_MS,
                    preferredHost = host,
                )
                if (verified != null) return Endpoint(verified, port)
            }
        }
        return null
    }

    private fun loopbackHosts(): List<String> = listOf("127.0.0.1", "::1")

    /**
     * Local non-loopback interface addresses, IPv4 first. adbd's TLS server is
     * usually reachable through loopback, but some builds only accept the
     * Wi-Fi/IPv6 address that mDNS advertised.
     */
    private fun localInterfaceHosts(): List<String> = runCatching {
        val result = ArrayList<String>()
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        interfaces.forEach { nif ->
            if (!nif.isUp || nif.isLoopback) return@forEach
            nif.inetAddresses.toList().forEach { address ->
                if (address.isLoopbackAddress || address.isAnyLocalAddress ||
                    address.isMulticastAddress
                ) return@forEach
                val host = address.hostAddress?.substringBefore('%')?.trim().orEmpty()
                if (host.isNotEmpty()) result.add(host)
            }
        }
        result.distinct().sortedWith(compareBy<String> { if (it.contains(':')) 1 else 0 })
    }.getOrDefault(emptyList())

    private fun probeLocalPort(
        port: Int,
        key: AdbKey,
        includeInterfaceHosts: Boolean,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        preferredHost: String? = null,
    ): String? {
        val hosts = LinkedHashSet<String>()
        if (!preferredHost.isNullOrBlank()) hosts += preferredHost
        hosts += loopbackHosts()
        if (includeInterfaceHosts) hosts += localInterfaceHosts()
        for (host in hosts) {
            if (AdbClient(host, port, key).probeEndpoint(connectTimeoutMs, readTimeoutMs)) {
                return host
            }
        }
        return null
    }

    private val DEFAULT_ADB_PORTS = (5555..5565).toList()

    private val PROPERTY_KEYS = listOf(
        "service.adb.tls_server.port",
        "persist.adb.tls_server.port",
        "service.adb.tcp.port",
        "persist.adb.tcp.port",
        "persist.sys.adb_wifi_port",
    )

    /** Ports explicitly published by Android settings / properties. */
    fun systemReportedPorts(context: Context): List<Int> {
        val ports = linkedSetOf<Int>()
        fun add(value: Int) {
            if (value in 1..65535) ports.add(value)
        }

        fun addRaw(raw: String?) {
            raw?.trim()?.toIntOrNull()?.let(::add)
        }
        val resolver = context.contentResolver
        runCatching {
            add(Settings.Global.getInt(resolver, "adb_wifi_port", -1))
        }
        runCatching {
            addRaw(Settings.Global.getString(resolver, "adb_wifi_port"))
        }
        runCatching {
            add(Settings.Secure.getInt(resolver, "adb_wifi_port", -1))
        }
        runCatching {
            addRaw(Settings.Secure.getString(resolver, "adb_wifi_port"))
        }

        var propertyReadSucceeded = false
        runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java)
            PROPERTY_KEYS.forEach { key ->
                (get.invoke(null, key) as? String)?.trim()?.toIntOrNull()?.let(::add)
            }
            propertyReadSucceeded = true
        }

        // Hidden-API restrictions can block the reflection above on newer OEM
        // builds. Running all getprop calls inside one shell avoids spawning
        // four processes and keeps the detection under a few dozen ms.
        if (!propertyReadSucceeded || ports.isEmpty()) {
            val command = PROPERTY_KEYS.joinToString("; ") { "/system/bin/getprop $it" }
            runWithTimeoutOutput(
                arrayOf("/system/bin/sh", "-c", command),
                timeoutMs = 320L,
            )?.lineSequence()?.forEach { line -> addRaw(line) }
        }
        return ports.toList()
    }

    private fun runWithTimeoutOutput(command: Array<String>, timeoutMs: Long): String? =
        runCatching {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { input ->
                        val buffer = CharArray(2048)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            synchronized(output) { output.append(buffer, 0, count) }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) runCatching { process.destroy() }
            runCatching { reader.join(100L) }
            synchronized(output) { output.toString() }
        }.getOrNull()

    /** Linux kernel ephemeral port range, e.g. Android 12's 32768..60999. */
    fun ephemeralPortRange(): IntRange? = runCatching {
        val parts = File("/proc/sys/net/ipv4/ip_local_port_range")
            .readText().trim().split(Regex("\\s+"))
        val low = parts[0].toInt()
        val high = parts[1].toInt()
        if (low in 1024..65535 && high in low..65535) low..high else null
    }.getOrNull()

    /**
     * Parses `/proc/net/tcp` or `/proc/net/tcp6` and returns every TCP port in
     * LISTEN state. Only fields needed for the port number are inspected.
     */
    fun parseListeningPorts(text: String): List<Int> {
        val result = linkedSetOf<Int>()
        text.lineSequence().drop(1).forEach { line ->
            val fields = line.trim().split(Regex("\\s+"))
            if (fields.size < 4) return@forEach
            if (!fields[3].equals("0A", ignoreCase = true)) return@forEach
            val local = fields[1]
            val colon = local.lastIndexOf(':')
            if (colon <= 0 || colon == local.lastIndex) return@forEach
            val port = local.substring(colon + 1).toIntOrNull(16) ?: return@forEach
            if (port in 1..65535) result.add(port)
        }
        return result.toList()
    }

    /** Reading procfs is cheap; cache failures so callers don't repeat them. */
    @Volatile
    private var procReadUnavailable = false

    fun procfsListeningPorts(): List<Int> {
        if (procReadUnavailable) return emptyList()
        val ports = linkedSetOf<Int>()
        var anyReadable = false
        for (path in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
            runCatching {
                val file = File(path)
                if (file.canRead()) {
                    val parsed = parseListeningPorts(file.readText())
                    anyReadable = true
                    ports.addAll(parsed)
                }
            }.onFailure { Log.v(TAG, "Unable to read $path", it) }
        }
        if (!anyReadable) procReadUnavailable = true
        return ports.toList()
    }

    /** Returns true when a TCP listener accepts connections on host:port. */
    fun isPortOpen(host: String, port: Int, timeoutMs: Int = 180): Boolean = runCatching {
        java.net.Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    /**
     * Non-blocking scan of localhost ports. Android wireless debugging picks a
     * high ephemeral port; the range below covers the platform allocator while
     * staying fast even when procfs is blocked by the ROM.
     */
    fun scanEphemeralPorts(
        range: IntRange = DEFAULT_SCAN_LOW..DEFAULT_SCAN_HIGH,
        excludePort: Int = -1,
    ): List<Int> = scanEphemeralPortsOn("127.0.0.1", range, excludePort)

    /**
     * Same fast sweep against an explicit host, including IPv6 loopback.
     * Each batch waits up to 80 ms for its connects to actually resolve
     * (instead of the old 25 ms cap), so a busy device cannot drop an open
     * adbd port; cancellation is checked between batches.
     */
    internal fun scanEphemeralPortsOn(
        host: String,
        range: IntRange,
        excludePort: Int = -1,
        shouldCancel: () -> Boolean = { false },
    ): List<Int> {
        val found = ArrayList<Int>()
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return found
        val selector = runCatching { Selector.open() }.getOrNull() ?: return found
        try {
            val queue = ArrayDeque<Int>()
            range.forEach { port -> if (port != excludePort) queue.add(port) }
            while (queue.isNotEmpty() && !shouldCancel()) {
                val pending = ArrayList<SocketChannel>(SCAN_BATCH_SIZE)
                while (pending.size < SCAN_BATCH_SIZE && queue.isNotEmpty()) {
                    val port = queue.removeFirst()
                    val channel = runCatching { SocketChannel.open() }.getOrNull() ?: continue
                    val immediate = runCatching {
                        channel.configureBlocking(false)
                        channel.connect(InetSocketAddress(address, port))
                    }.getOrDefault(false)
                    if (immediate) {
                        found.add(port)
                        runCatching { channel.close() }
                        continue
                    }
                    val registered = runCatching {
                        channel.register(selector, SelectionKey.OP_CONNECT, port)
                        true
                    }.getOrDefault(false)
                    if (!registered) {
                        runCatching { channel.close() }
                        continue
                    }
                    pending.add(channel)
                }
                if (pending.isEmpty()) continue
                val alive = pending.toMutableList()
                val deadlineNanos = System.nanoTime() + SCAN_BATCH_WAIT_MS * 1_000_000L
                while (alive.isNotEmpty() && !shouldCancel()) {
                    val remainingMs = (deadlineNanos - System.nanoTime() + 999_999L) / 1_000_000L
                    if (remainingMs <= 0L) break
                    val ready = runCatching { selector.select(minOf(remainingMs, 16L)) }.getOrDefault(0)
                    if (ready <= 0) continue
                    val iterator = selector.selectedKeys().iterator()
                    while (iterator.hasNext()) {
                        val key = iterator.next()
                        iterator.remove()
                        val channel = key.channel() as? SocketChannel
                        val port = key.attachment() as? Int
                        if (channel != null && port != null) {
                            val connected = runCatching {
                                if (channel.isConnectionPending) channel.finishConnect() else channel.isConnected
                            }.getOrDefault(false)
                            if (connected) found.add(port)
                            alive.remove(channel)
                        }
                        runCatching { key.cancel() }
                        channel?.let { runCatching { it.close() } }
                    }
                    alive.removeAll { !it.isOpen || !it.isRegistered }
                }
                alive.forEach { runCatching { it.close() } }
                runCatching { selector.selectNow() }
                selector.selectedKeys().clear()
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Local port scan failed", error)
        } finally {
            runCatching { selector.close() }
        }
        return found.distinct()
    }
}