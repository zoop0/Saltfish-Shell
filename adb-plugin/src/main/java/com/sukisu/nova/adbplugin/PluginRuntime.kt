package com.sukisu.nova.adbplugin

import android.content.Context
import android.content.SharedPreferences
import com.sukisu.nova.stellaradb.AdbClient
import com.sukisu.nova.stellaradb.AdbKey
import com.sukisu.nova.stellaradb.StellarWireless
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 插件进程内共享运行时：所有无线调试连接均由 Stellar 无线调试框架
 * （AdbKey / AdbClient / AdbMdns / AdbPairingClient）创建与维护。
 */
internal object PluginRuntime {
    @Volatile
    var appContext: Context? = null

    val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "saltfish-adb-plugin").apply { isDaemon = true }
    }

    @Volatile
    var activeClient: AdbClient? = null

    @Volatile
    var activeHost: String = "127.0.0.1"

    @Volatile
    var activePort: Int = -1

    @Volatile
    var currentScanCancel: AtomicBoolean? = null

    val stateLock = Any()

    val commandLock = Any()

    val prefs: SharedPreferences
        get() = (appContext ?: error("plugin context not ready"))
            .getSharedPreferences("adb_plugin_keys", Context.MODE_PRIVATE)

    @Volatile
    private var cachedKey: AdbKey? = null

    /** Stellar 默认密钥名 `stellar`，保存在插件私有 prefs 的 adbkey 字段。 */
    val adbKey: AdbKey
        get() = cachedKey ?: synchronized(this) {
            cachedKey ?: StellarWireless.createKey(prefs, "stellar").also { cachedKey = it }
        }

    fun clearKeyCache() {
        synchronized(this) { cachedKey = null }
    }

    fun hasStoredKey(): Boolean = runCatching { prefs.contains("adbkey") }.getOrDefault(false)
}
