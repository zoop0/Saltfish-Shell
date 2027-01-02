package com.sukisu.nova.adb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

/**
 * 受签名权限 BIND_ADB_PLUGIN 保护的 Root 激活入口。
 *
 * 插件是独立 APK / 独立 UID，可能没有获得 Root 管理器授权；而主应用 Saltfish
 * 已经有 Root 授权。插件激活页的 Root 流程通过 contentResolver.call 让主应用
 * 进程真实执行 su 检测、写入会话状态并启动内嵌 Stellar 服务。
 */
class RootActivationProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return error("上下文不可用")
        if (method != "activateRoot") return error("未知方法：$method")
        // Prefer a recent cached probe (zero extra su prompt); fall back to one
        // single fresh su invocation if the cache says unavailable/expired.
        var probe = runCatching { RootAccess.probe(force = false) }.getOrNull()
        if (probe == null || !probe.available) {
            probe = runCatching { RootAccess.probe(force = true) }.getOrElse {
                return error("Root 检测异常：${it.message ?: "未知错误"}")
            }
        }
        if (!probe.available) {
            return Bundle().apply {
                putBoolean("ok", false)
                putString("message", probe.summary)
            }
        }
        val prefs = ctx.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
        val bootCount = runCatching {
            Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        AdbSessionManager.installRoot(permanent = probe.permanent)
        prefs.edit()
            .putBoolean("activated", true)
            .putString("backend", if (probe.permanent) "root" else "jailbreak")
            .putString("transport", "root")
            .putInt("shell_uid", 0)
            .putString("last_method", "ROOT_DEBUG")
            .putString("last_device_model", android.os.Build.MODEL)
            .apply()
        ShellUptime.start(prefs, bootCount)
        val started = runCatching { StellarCompatService.startFromRoot(ctx) }.getOrDefault(false)
        if (!started) {
            return error("Root 已授权，但内嵌 Stellar 服务启动失败：${StellarCompatService.lastError ?: "未知原因"}")
        }
        return Bundle().apply {
            putBoolean("ok", true)
            putBoolean("permanent", probe.permanent)
            putString("mode", probe.mode.name)
            putString("summary", probe.summary)
            putBoolean("serviceRunning", true)
        }
    }

    private fun error(message: String): Bundle = Bundle().apply {
        putBoolean("ok", false)
        putString("message", message)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
