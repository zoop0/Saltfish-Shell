package com.sukisu.nova.adb

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * 被动 Shell 权限申请入口。
 *
 * 需要 Shell 权限的应用无需等 Saltfish 扫描安装列表，可主动调用：
 *
 *   Bundle result = getContentResolver().call(
 *       Uri.parse("content://<Saltfish 包名>.shellrequest"),
 *       "request",
 *       null,
 *       null
 *   );
 *
 * Provider 使用 getCallingPackage() 识别真实调用方包名，记录申请并通知
 * Shell 权限页置顶展示；用户检查包名并允许后才会进入管理列表。
 */
class ShellRequestProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val context = context ?: return Bundle().apply { putBoolean("accepted", false) }
        val caller = runCatching { callingPackage }.getOrNull()
            ?: extras?.getString("packageName")
        val result = Bundle()
        when (method) {
            "request", "requestPermission", "requestShellPermission" -> {
                val accepted = !caller.isNullOrBlank() &&
                    ShellRequestStore.record(context, caller, ShellRequestStore.SOURCE_PROVIDER)
                result.putBoolean("accepted", accepted)
                result.putBoolean("pending", !caller.isNullOrBlank() && caller in ShellRequestStore.pendingPackages(context))
                result.putString("packageName", caller)
            }
            "isAuthorized", "check" -> {
                val authorized = !caller.isNullOrBlank() &&
                    (caller in ShellPermissionManager.approvedPackages(context) ||
                        caller in ShellPermissionManager.authorizedPackages(context))
                result.putBoolean("authorized", authorized)
                result.putString("packageName", caller)
            }
            else -> result.putBoolean("accepted", false)
        }
        return result
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}