package com.sukisu.nova.adb

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Process
import android.content.Context
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Exposes the verified UID 2000 ADB Shell session to apps explicitly allowed by the user.
 * The Binder caller UID is checked on every call; package names alone are never trusted.
 */
class ShellPermissionService : Service() {
    private val binder = object : IShellCommandService.Stub() {
        override fun hasShellPermission(): Boolean =
            AdbSessionManager.isConnected() && isCallingUidAllowed(Binder.getCallingUid())

        override fun execute(command: String): String {
            val callingUid = Binder.getCallingUid()
            enforceCallingUidAllowed(callingUid)
            return try {
                val result = runBlocking(Dispatchers.IO) {
                    AdbSessionManager.executeStreamingWithExit(command) { _, _ -> }
                }
                JSONObject()
                    .put("stdout", result.stdout)
                    .put("stderr", result.stderr)
                    .put("exitCode", result.exitCode ?: JSONObject.NULL)
                    .toString()
            } catch (error: Throwable) {
                JSONObject()
                    .put("error", error.message ?: "ADB Shell command failed")
                    .toString()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private fun enforceCallingUidAllowed(uid: Int) {
        if (!AdbSessionManager.isConnected()) {
            ShellMonitorEventBus.publish(
                "权限请求",
                "UID $uid 请求 Shell 能力失败：ADB Shell 会话未连接",
                isError = true,
            )
            throw IllegalStateException("ADB Shell session is not connected")
        }
        if (!isCallingUidAllowed(uid)) {
            ShellMonitorEventBus.publish(
                "权限请求",
                "UID $uid 请求 Shell 能力被拒绝：未加入授权名单",
                isError = true,
            )
            throw SecurityException("This application has not been granted Saltfish Shell access")
        }
        ShellMonitorEventBus.publish("权限请求", "UID $uid 的 Shell 请求已通过授权校验")
    }

    private fun isCallingUidAllowed(uid: Int): Boolean {
        if (uid == Process.myUid()) return true
        val packages = packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        if (packages.isEmpty()) return false

        val allowedPackages = getSharedPreferences(
            "saltfish_shell_app_permissions",
            Context.MODE_PRIVATE,
        ).getStringSet("allowed_packages", emptySet()).orEmpty()

        // Shared-UID packages are treated as one security principal: every package
        // sharing the UID must be allowed, preventing an unlisted sibling app bypass.
        return packages.all { it in allowedPackages }
    }
}
