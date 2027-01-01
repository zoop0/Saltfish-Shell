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
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Stellar 无线调试基础入口：所有端口发现、配对、连接都走 Stellar 的
 * AdbMdns / AdbPairingClient / AdbClient / AdbKey，不再使用自有扫描逻辑。
 */
object StellarWireless {
    fun createKey(prefs: SharedPreferences, name: String = "stellar"): AdbKey =
        AdbKey(PreferenceAdbKeyStore(prefs), name)

    fun systemAdbPort(): Int {
        val value = runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getInt = clazz.getMethod("getInt", String::class.java, Int::class.javaPrimitiveType)
            listOf("service.adb.tcp.port", "persist.adb.tcp.port")
                .map { getInt.invoke(null, it, -1) as Int }
                .firstOrNull { it > 0 }
        }.getOrNull()
        return value ?: -1
    }

    /** mDNS 只发现本机无线调试端口（Stellar AdbMdns 已过滤非本机地址与端口占用校验）。 */
    suspend fun discoverPort(
        context: Context,
        serviceType: String,
        timeoutMs: Long = 12_000L,
    ): Int = withTimeoutOrNull(timeoutMs) {
        val result = CompletableDeferred<Int>()
        val mdns = AdbMdns(
            context = context,
            serviceType = serviceType,
            observer = { port -> if (port > 0) result.complete(port) },
            maxRefreshCount = 20,
        )
        mdns.start()
        val port = runCatching { result.await() }.getOrDefault(-1)
        runCatching { mdns.destroy() }
        port
    } ?: -1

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
