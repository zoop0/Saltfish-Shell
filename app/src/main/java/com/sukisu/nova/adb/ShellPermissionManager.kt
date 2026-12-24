package com.sukisu.nova.adb

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Real runtime-permission manager backed by the verified ADB Shell session.
 * Grant/revoke is performed with `pm grant` / `pm revoke` as uid 2000 and the
 * resulting state is read back from `dumpsys package`; nothing is reported as
 * granted unless the package manager actually reports granted=true.
 */
object ShellPermissionManager {
    data class AppItem(val packageName: String, val label: String)
    data class PermissionState(val permission: String, val label: String, val granted: Boolean)

    private const val PREFS = "saltfish_shell_permissions"
    private const val KEY_PACKAGES = "granted_packages"
    private val safePackage = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val safePermission = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")

    fun authorizedPackageCount(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PACKAGES, emptySet()).orEmpty().size

    private fun recordPackages(context: Context, packageName: String, grantedAny: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toMutableSet()
        if (grantedAny) current.add(packageName) else current.remove(packageName)
        prefs.edit().putStringSet(KEY_PACKAGES, current).apply()
    }

    suspend fun listUserApps(context: Context): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val apps = pm.getInstalledApplications(0).mapNotNull { info ->
            val isUser = (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (!isUser || info.packageName == context.packageName) return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrNull()
                .orEmpty().ifBlank { info.packageName }
            AppItem(info.packageName, label)
        }
        apps.sortedWith(compareBy({ it.label.lowercase() }, { it.packageName }))
    }

    private fun isDangerousPermission(pm: PackageManager, permission: String): Boolean {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPermissionInfo(permission, 0)
            } else {
                pm.getPermissionInfo(permission, 0)
            }
            val base = info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
            base == PermissionInfo.PROTECTION_DANGEROUS
        }.getOrDefault(false)
    }

    private fun permissionLabel(pm: PackageManager, permission: String): String {
        val short = permission.substringAfterLast('.')
        return runCatching {
            val info = pm.getPermissionInfo(permission, 0)
            info.loadLabel(pm).toString().ifBlank { short }
        }.getOrDefault(short)
    }

    private fun requestedDangerousPermissions(context: Context, packageName: String): List<String> {
        val pm = context.packageManager
        val info = runCatching {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        }.getOrNull() ?: return emptyList()
        return info.requestedPermissions.orEmpty()
            .distinct()
            .filter { isDangerousPermission(pm, it) }
    }

    private fun parseGranted(dump: String, permission: String): Boolean {
        val match = Regex("""${Regex.escape(permission)}:\s+granted=(true|false)""").find(dump)
        return match?.groupValues?.getOrNull(1) == "true"
    }

    suspend fun loadPermissionStates(context: Context, packageName: String): List<PermissionState> =
        withContext(Dispatchers.IO) {
            if (!safePackage.matches(packageName)) return@withContext emptyList()
            val permissions = requestedDangerousPermissions(context, packageName)
            if (permissions.isEmpty()) return@withContext emptyList()
            val dump = runCatching {
                if (AdbSessionManager.isConnected()) AdbSessionManager.execute("dumpsys package $packageName") else ""
            }.getOrDefault("")
            val pm = context.packageManager
            permissions.map { permission ->
                PermissionState(
                    permission = permission,
                    label = permissionLabel(pm, permission),
                    granted = dump.isNotEmpty() && parseGranted(dump, permission),
                )
            }
        }

    suspend fun setPermission(
        context: Context,
        packageName: String,
        permission: String,
        grant: Boolean,
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        if (!AdbSessionManager.isConnected()) {
            return@withContext Result.failure(IllegalStateException("ADB Shell 会话未连接"))
        }
        if (!safePackage.matches(packageName) || !safePermission.matches(permission)) {
            return@withContext Result.failure(IllegalArgumentException("包名或权限名无效"))
        }
        val action = if (grant) "grant" else "revoke"
        val command = "pm $action --user 0 $packageName $permission"
        val result = runCatching {
            val execution = AdbSessionManager.executeStreamingWithExit(command) { _, _ -> }
            val combined = execution.stdout + execution.stderr
            val failed = (execution.exitCode != null && execution.exitCode != 0) ||
                combined.contains("Exception") || combined.contains("Error") ||
                combined.contains("Failure", ignoreCase = true) || combined.contains("not change", ignoreCase = true)
            if (failed) {
                error(combined.trim().ifBlank { "pm $action 执行失败" })
            }
            // Read the real package-manager state back instead of trusting the command's silence.
            val dump = AdbSessionManager.execute("dumpsys package $packageName")
            val grantedNow = parseGranted(dump, permission)
            val changed = grantedNow == grant
            val allStates = loadPermissionStates(context, packageName)
            recordPackages(context, packageName, allStates.any { it.granted })
            ShellMonitor.log(
                if (grant) "申请权限 $permission -> ${if (grantedNow) "已授予" else "未授予"}"
                else "撤销权限 $permission -> ${if (!grantedNow) "已撤销" else "仍已授予"}",
                packageName = packageName,
                kind = "PERM",
            )
            if (!changed) error("权限状态未改变（当前 granted=$grantedNow）")
            grantedNow
        }
        result.onFailure {
            ShellMonitor.log(
                "${if (grant) "申请权限" else "撤销权限"} $permission 失败：${it.message.orEmpty()}",
                packageName = packageName,
                kind = "PERM",
            )
        }
        result
    }
}