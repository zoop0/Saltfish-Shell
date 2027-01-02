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
package com.sukisu.nova.stellaradb

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Stellar 无线调试基础入口：所有端口发现、配对、连接都走 Stellar 的
 * AdbMdns / AdbPairingClient / AdbClient / AdbKey，不再使用自有扫描逻辑。
 */
object StellarWireless {
    fun createKey(prefs: SharedPreferences, name: String = "stellar"): AdbKey =
        AdbKey(PreferenceAdbKeyStore(prefs), name)

    /**
     * Same source as Stellar's EnvironmentUtils (hidden SystemProperties), with
     * shell `getprop` / Settings.Global fallbacks because hidden-API reflection
     * is blocked on newer Android releases.
     */
    fun systemAdbPort(context: Context? = null): Int {
        val keys = listOf("service.adb.tcp.port", "service.adb.tls.port", "persist.adb.tcp.port")
        val reflected = runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getInt = clazz.getMethod("getInt", String::class.java, Int::class.javaPrimitiveType)
            keys.map { key ->
                runCatching { getInt.invoke(null, key, -1) as Int }.getOrDefault(-1)
            }.firstOrNull { it > 0 }
        }.getOrNull()
        if (reflected != null && reflected in 1..65535) return reflected

        for (key in keys) {
            val prop = runCatching {
                val process = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
                val text = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
                runCatching { process.waitFor() }
                text.toIntOrNull()
            }.getOrNull()
            if (prop != null && prop in 1..65535) return prop
        }

        if (context != null) {
            val resolver = context.applicationContext.contentResolver
            for (key in listOf("adb_wifi_port", "adb_port", "adb_tls_port")) {
                val value = runCatching { Settings.Global.getInt(resolver, key, -1) }.getOrDefault(-1)
                if (value in 1..65535) return value
            }
        }
        return -1
    }

    /**
     * Starts Stellar's AdbMdns on the main looper exactly like the original
     * StarterScreen does, then awaits the first local ADB service port.
     */
    suspend fun discoverPort(
        context: Context,
        serviceType: String,
        timeoutMs: Long = 15_000L,
    ): Int {
        val appContext = context.applicationContext
        val result = CompletableDeferred<Int>()
        val mdns = AdbMdns(
            context = appContext,
            serviceType = serviceType,
            observer = { port -> if (port > 0) result.complete(port) },
            maxRefreshCount = 100,
        )
        val main = Handler(Looper.getMainLooper())
        main.post { runCatching { mdns.start() }.onFailure { result.complete(-1) } }
        return try {
            withTimeoutOrNull(timeoutMs) { result.await() } ?: -1
        } finally {
            main.post { runCatching { mdns.destroy() } }
        }
    }

    /** Best-effort local listening ports; only used for explicit diagnostics. */
    fun procNetListeningPorts(): List<Int> {
        val result = LinkedHashSet<Int>()
        for (path in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
            runCatching {
                val lines = java.io.File(path).readLines()
                for (line in lines.drop(1)) {
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size < 4 || cols[3].uppercase() != "0A") continue
                    val local = cols[1]
                    val portHex = local.substringAfterLast(':', "")
                    val port = portHex.toIntOrNull(16) ?: continue
                    if (port in 1024..65535) result.add(port)
                }
            }
        }
        return result.toList()
    }

    /**
     * Stellar 风格校验：真实 ADB 连接 + `id` 必须为 uid=2000(shell) 或 uid=0(root)。
     * 返回 null 表示失败；返回 uid 表示成功。
     */
    fun verifyUid(client: AdbClient): Int? {
        val out = StringBuilder()
        runCatching {
            client.shellCommand("id") { bytes -> out.append(String(bytes, Charsets.UTF_8)) }
        }.onFailure { return null }
        val text = out.toString()
        val uid = Regex("uid=(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return uid.takeIf { it == 2000 || it == 0 }
    }

    fun portOpen(host: String, port: Int, timeoutMs: Int = 300): Boolean = runCatching {
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(host, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    fun elapsedSince(start: Long): Long = SystemClock.elapsedRealtime() - start
}
