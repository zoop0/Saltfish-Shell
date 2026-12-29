package com.sukisu.nova.adbplugin

import android.content.Context
import android.content.SharedPreferences
import com.sukisu.nova.adb.AdbClient
import com.sukisu.nova.adb.AdbKey
import com.sukisu.nova.adb.AdbKeyHolder
import com.sukisu.nova.adb.PreferenceAdbKeyStore
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 插件进程内共享运行时：无论主应用绑定 AdbPluginService 还是兼容服务，
 * 都访问同一份 ADB 连接、扫描取消标记和密钥，避免配对页退出后连接丢失。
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

    /** ADB 连接同一时刻只能跑一条 Shell 流（客户端按顺序读取单连接上的包）。 */
    val commandLock = Any()

    val prefs: SharedPreferences
        get() = (appContext ?: error("plugin context not ready"))
            .getSharedPreferences("adb_plugin_keys", Context.MODE_PRIVATE)

    /**
     * 不要做成 lazy：ACTION_REPAIR / resetKey 会清空 prefs 与 AdbKeyHolder，
     * 下一次配对必须重新生成并落到同一份 plugin prefs 里的新密钥。
     */
    val adbKey: AdbKey
        get() = AdbKeyHolder.get(PreferenceAdbKeyStore(prefs), "Saltfish ADB Plugin")

    fun hasStoredKey(): Boolean = runCatching { prefs.contains("adbkey") }.getOrDefault(false)
}
