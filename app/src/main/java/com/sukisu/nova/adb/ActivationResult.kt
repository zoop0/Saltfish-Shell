package com.sukisu.nova.adb

import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.sukisu.nova.adbplugin.AdbPluginManager

/**
 * 插件激活页完成真实的 Stellar ADB / TCP 连接或 Root 扫描后，通过签名级广播
 * 把结果交给主应用。主应用只负责落盘会话状态与 Shell 计时，不再承载任何
 * 无线调试配对、端口扫描或连接逻辑。
 */
object ActivationResult {
    const val ACTION = "com.sukisu.nova.action.ADB_ACTIVATION_RESULT"

    fun apply(context: Context, data: Intent) {
        val backend = data.getStringExtra("backend")?.takeIf {
            it == "adb_shell" || it == "root" || it == "jailbreak"
        } ?: "adb_shell"
        val uid = data.getIntExtra("uid", if (backend == "adb_shell") 2000 else 0)
        if (backend == "adb_shell" && uid != 2000 && uid != 0) return
        if (backend != "adb_shell" && uid != 0) return
        val host = data.getStringExtra("host").orEmpty().ifBlank { "127.0.0.1" }
        val port = data.getIntExtra("port", -1)
        val model = data.getStringExtra("model").orEmpty()
        val method = data.getStringExtra("method").orEmpty()
        val permanent = data.getBooleanExtra("permanent", false)

        if (backend == "adb_shell") {
            runCatching { AdbPluginManager.ensureBoundSync(9000L) }
            AdbSessionManager.installPluginSession()
        } else {
            // Root was granted to the ADB plugin itself; the main app must
            // never call `su` again and all root commands route through plugin.
            AdbSessionManager.installRoot(permanent, viaPlugin = true)
        }

        val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        val bootCount = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        prefs.edit()
            .putBoolean("activated", true)
            .putString("backend", backend)
            .putBoolean("root_via_plugin", backend != "adb_shell")
            .putString("transport", if (backend == "adb_shell") "plugin" else "root")
            .putInt("shell_uid", uid)
            .putString("last_method", method)
            .putString("last_plugin_host", host)
            .putInt("last_plugin_port", port)
            .putString("last_device_model", model)
            .apply()
        ShellUptime.start(prefs, bootCount)
        StellarCompatService.ensureRunningAsync(context)
    }
}
