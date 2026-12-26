package com.sukisu.nova.adb

import android.content.Context
import android.provider.Settings
import android.util.Log
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel

/**
 * Finds the local adbd TLS connect endpoint without depending solely on mDNS.
 *
 * Android's wireless debugging advertises `_adb-tls-connect._tcp` over mDNS,
 * but many OEM ROMs (ColorOS / Realme UI / HarmonyOS) and VPNs drop multicast
 * traffic, leaving a successfully paired device stuck forever at "pairing
 * succeeded, connecting...". Shizuku avoids this with a manual port fallback;
 * Saltfish instead discovers the port automatically:
 *
 *  1. system-reported `adb_wifi_port` / `service.adb.tls_server.port`
 *  2. every listening loopback port from `/proc/net/tcp{,6}`
 *  3. a last-resort non-blocking scan of adbd's ephemeral port range
 *
 * Every candidate is still verified with a real ADB TLS handshake and a
 * `UID 2000` check before the session is accepted, so guessing ports can
 * never produce a fake activation.
 */
object AdbLocalEndpointFinder {
    private const val TAG = "AdbEndpointFinder"

    private val PROPERTY_KEYS = listOf(
        "service.adb.tls_server.port",
        "persist.adb.tls_server.port",
        "service.adb.tcp.port",
        "persist.adb.tcp.port",
    )

    /** Ports explicitly published by Android settings / properties. */
    fun systemReportedPorts(context: Context): List<Int> {
        val ports = linkedSetOf<Int>()
        fun add(value: Int) {
            if (value in 1..65535) ports.add(value)
        }

        runCatching {
            add(Settings.Global.getInt(context.contentResolver, "adb_wifi_port", -1))
        }

        runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java)
            PROPERTY_KEYS.forEach { key ->
                (get.invoke(null, key) as? String)?.trim()?.toIntOrNull()?.let(::add)
            }
        }

        // Hidden-API restrictions can block the reflection above on newer OEM
        // builds; the getprop helper binary remains readable.
        PROPERTY_KEYS.forEach { key ->
            runCatching {
                val process = ProcessBuilder("/system/bin/getprop", key)
                    .redirectErrorStream(true)
                    .start()
                val done = process.waitFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (!done) {
                    process.destroy()
                    return@runCatching
                }
                process.inputStream.bufferedReader().use { reader ->
                    reader.readLine()?.trim()?.toIntOrNull()?.let(::add)
                }
            }
        }

        runCatching {
            val process = ProcessBuilder("/system/bin/settings", "get", "global", "adb_wifi_port")
                .redirectErrorStream(true)
                .start()
            val done = process.waitFor(450, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!done) {
                process.destroy()
                return@runCatching
            }
            process.inputStream.bufferedReader().use { reader ->
                reader.readLine()?.trim()?.toIntOrNull()?.let(::add)
            }
        }
        return ports.toList()
    }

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

    /** Returns true when a TCP listener accepts connections on localhost. */
    fun isPortOpen(host: String, port: Int, timeoutMs: Int = 180): Boolean = runCatching {
        Socket().use { socket ->
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    /**
     * Non-blocking scan of localhost ports. Android wireless debugging picks a
     * high ephemeral port; the range below covers the platform allocator while
     * staying fast (typically well under two seconds) even when procfs is
     * blocked by the ROM.
     */
    fun scanEphemeralPorts(
        range: IntRange = 30000..50000,
        excludePort: Int = -1,
    ): List<Int> {
        val found = ArrayList<Int>()
        val selector = runCatching { Selector.open() }.getOrNull() ?: return found
        val batchSize = 256
        try {
            val queue = ArrayDeque<Int>()
            range.forEach { port -> if (port != excludePort) queue.add(port) }
            while (queue.isNotEmpty()) {
                val channels = ArrayList<SocketChannel>(batchSize)
                while (channels.size < batchSize && queue.isNotEmpty()) {
                    val port = queue.removeFirst()
                    val channel = runCatching { SocketChannel.open() }.getOrNull() ?: continue
                    val immediate = runCatching {
                        channel.configureBlocking(false)
                        channel.connect(InetSocketAddress("127.0.0.1", port))
                    }.getOrDefault(false)
                    if (immediate) {
                        found.add(port)
                        runCatching { channel.close() }
                        continue
                    }
                    var registered = false
                    runCatching {
                        channel.register(selector, SelectionKey.OP_CONNECT, port)
                        registered = true
                    }
                    if (!registered) {
                        runCatching { channel.close() }
                        continue
                    }
                    channels.add(channel)
                }
                if (channels.isEmpty()) continue
                val deadline = System.currentTimeMillis() + 140L
                var pending = channels.size
                while (pending > 0) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    val ready = runCatching { selector.select(remaining) }.getOrDefault(0)
                    if (ready <= 0) continue
                    val keys = selector.selectedKeys()
                    val iterator = keys.iterator()
                    while (iterator.hasNext()) {
                        val key = iterator.next()
                        iterator.remove()
                        val channel = key.channel() as? SocketChannel ?: continue
                        val port = key.attachment() as? Int ?: continue
                        val connected = runCatching {
                            if (channel.isConnectionPending) channel.finishConnect() else channel.isConnected
                        }.getOrDefault(false)
                        if (connected) found.add(port)
                        runCatching { key.cancel() }
                        runCatching { channel.close() }
                        pending--
                    }
                }
                channels.forEach { runCatching { it.close() } }
                selector.selectNow()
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