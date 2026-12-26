package com.sukisu.nova.adb

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.icu.text.Transliterator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Real runtime-permission manager backed by the verified ADB Shell session.
 * Grant/revoke is performed with `pm grant` / `pm revoke` as uid 2000 and the
 * resulting state is read back from `dumpsys package` (with a PackageManager
 * flag fallback for OEM builds that bury the runtime-permission block).
 * Nothing is reported as granted unless the system reports granted=true.
 */
object ShellPermissionManager {
    data class AppItem(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
        val requiredPermissionCount: Int,
        val grantedPermissionCount: Int,
        val sortLetter: String,
        val reasons: List<String> = emptyList(),
    )

    data class InstalledApp(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
    )

    data class PermissionState(
        val permission: String,
        val label: String,
        val granted: Boolean,
    )

    data class PermissionLoad(
        val states: List<PermissionState>,
        val error: String? = null,
        /** True when the dump was parsed; false when PackageManager flags had to be used. */
        val fromDump: Boolean = true,
    )

    private const val PREFS = "saltfish_shell_permissions"
    // PackageInfo.REQUESTED_PERMISSION_GRANTED is bit 0. Keep the literal here because
    // recent SDK stubs expose the constant through a different integer type.
    private const val REQUESTED_PERMISSION_GRANTED_FLAG = 1
    private const val KEY_PACKAGES = "granted_packages"
    private val safePackage = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val safePermission = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val dangerousCache = ConcurrentHashMap<String, Boolean>()
    private val labelCache = ConcurrentHashMap<String, String>()

    private val latinTransliterator: Transliterator? by lazy {
        runCatching { Transliterator.getInstance("Han-Latin; Latin-ASCII") }.getOrNull()
    }

    fun authorizedPackageCount(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PACKAGES, emptySet()).orEmpty().size

    private fun recordPackages(context: Context, packageName: String, grantedAny: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toMutableSet()
        if (grantedAny) current.add(packageName) else current.remove(packageName)
        prefs.edit().putStringSet(KEY_PACKAGES, current).apply()
        // Behaviour-history fallback: once the user authorises an app it stays
        // in the Shell target list even if it later stops matching DEX/component detection.
        ShellTargetScanner.recordAuthorized(context, packageName, grantedAny)
    }

    private const val PACKAGE_FLAGS = PackageManager.GET_PERMISSIONS or
        PackageManager.GET_ACTIVITIES or
        PackageManager.GET_SERVICES or
        PackageManager.GET_RECEIVERS or
        PackageManager.GET_PROVIDERS or
        PackageManager.GET_META_DATA

    /**
     * Lists ONLY apps that actually talk to Shizuku / need Shell access. The
     * six-layer [ShellTargetScanner] filters out games, ordinary tools and
     * unrelated preinstalled system apps; results are cached by versionCode.
     */
    /** True while the permission list is being enumerated/scanned; keepalive probes pause. */
    @Volatile
    var isListing: Boolean = false
        private set

    suspend fun listApps(
        context: Context,
        includeSystem: Boolean = false,
    ): List<AppItem> {
        isListing = true
        return try {
            listAppsInternal(context, includeSystem)
        } finally {
            isListing = false
        }
    }

    private suspend fun listAppsInternal(
        context: Context,
        includeSystem: Boolean = false,
    ): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installed = runCatching {
            pm.getInstalledPackages(PACKAGE_FLAGS)
        }.getOrElse { emptyList() }
        val detected = ShellTargetScanner.scan(context, installed, includeSystem)

        installed.mapNotNull { pkg ->
            val info = pkg.applicationInfo ?: return@mapNotNull null
            if (info.packageName == context.packageName) return@mapNotNull null
            val isSystem = isSystemApp(info)
            if (!includeSystem && isSystem) return@mapNotNull null
            val scan = detected[info.packageName] ?: return@mapNotNull null
            val dangerous = dangerousPermissions(pm, pkg)
            val label = appLabel(pm, info).ifBlank { info.packageName }
            val flags: IntArray = pkg.requestedPermissionsFlags ?: IntArray(0)
            val raw = pkg.requestedPermissions.orEmpty()
            val granted = dangerous.count { permission ->
                val index = raw.indexOf(permission)
                index >= 0 && index < flags.size &&
                    (flags[index] and REQUESTED_PERMISSION_GRANTED_FLAG) != 0
            }
            AppItem(
                packageName = info.packageName,
                label = label,
                isSystem = isSystem,
                requiredPermissionCount = dangerous.size,
                grantedPermissionCount = granted,
                sortLetter = sortLetterFor(label),
                reasons = scan.reasons,
            )
        }.sortedWith(
            compareBy(
                { it.sortLetter },
                { it.label.lowercase(Locale.ROOT) },
                { it.packageName },
            ),
        )
    }

    /** All installed apps for the manual whitelist search dialog (no DEX scan). */
    suspend fun listAllInstalledApps(context: Context): List<InstalledApp> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installed = runCatching {
            pm.getInstalledPackages(0)
        }.getOrElse { emptyList() }
        installed.mapNotNull { pkg ->
            val info = pkg.applicationInfo ?: return@mapNotNull null
            if (info.packageName == context.packageName) return@mapNotNull null
            InstalledApp(
                packageName = info.packageName,
                label = appLabel(pm, info).ifBlank { info.packageName },
                isSystem = isSystemApp(info),
            )
        }.sortedWith(compareBy({ it.label.lowercase(Locale.ROOT) }, { it.packageName }))
    }

    fun addManualCandidate(context: Context, packageName: String) {
        if (!safePackage.matches(packageName)) return
        ShellTargetScanner.addManualCandidate(context, packageName)
    }

    fun removeCandidate(context: Context, packageName: String) {
        ShellTargetScanner.removeCandidate(context, packageName)
    }

    suspend fun listUserApps(context: Context): List<AppItem> = listApps(context, includeSystem = false)

    suspend fun listSystemApps(context: Context): List<AppItem> = listApps(context, includeSystem = true)
        .filter { it.isSystem }

    private fun isSystemApp(info: ApplicationInfo): Boolean =
        (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0

    private fun appLabel(pm: PackageManager, info: ApplicationInfo): String =
        runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)

    private fun dangerousPermissions(pm: PackageManager, pkg: PackageInfo): List<String> =
        pkg.requestedPermissions.orEmpty()
            .distinct()
            .filter { isDangerousPermission(pm, it) }

    /**
     * Chinese and Latin labels both map into A-Z. Chinese is transliterated with
     * the platform ICU transliterator available since Android 7, so a label like
     * "相机" sorts under X instead of dumping every Chinese app into "#".
     */
    fun sortLetterFor(label: String): String {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return "#"
        val latin = runCatching { latinTransliterator?.transliterate(trimmed) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: trimmed
        val first = latin.firstOrNull { it.isLetter() } ?: return "#"
        val upper = first.uppercaseChar()
        return if (upper in 'A'..'Z') upper.toString() else "#"
    }

    private fun isDangerousPermission(pm: PackageManager, permission: String): Boolean =
        dangerousCache.getOrPut(permission) {
            runCatching {
                val info = pm.getPermissionInfo(permission, 0)
                val base = info.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE
                base == PermissionInfo.PROTECTION_DANGEROUS
            }.getOrDefault(false)
        }

    private fun permissionLabel(pm: PackageManager, permission: String): String =
        labelCache.getOrPut(permission) {
            val short = permission.substringAfterLast('.')
            runCatching {
                val info = pm.getPermissionInfo(permission, 0)
                info.loadLabel(pm).toString().ifBlank { short }
            }.getOrDefault(short)
        }

    private fun requestedDangerousPermissions(pm: PackageManager, packageName: String): List<String> {
        val info = runCatching {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        }.getOrNull() ?: return emptyList()
        return dangerousPermissions(pm, info)
    }

    /** Local PackageManager state used for summaries and as an OEM dump fallback. */
    private fun localPermissionStates(
        pm: PackageManager,
        packageName: String,
        permissions: List<String>,
    ): List<Pair<String, Boolean>> {
        val info = runCatching {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        }.getOrNull() ?: return permissions.map { it to false }
        val raw = info.requestedPermissions.orEmpty()
        val flags: IntArray = info.requestedPermissionsFlags ?: IntArray(0)
        return permissions.map { permission ->
            val index = raw.indexOf(permission)
            val granted = index >= 0 && index < flags.size &&
                (flags[index] and REQUESTED_PERMISSION_GRANTED_FLAG) != 0
            permission to granted
        }
    }

    /**
     * Reads runtime permission state for one package. The dump is parsed with
     * [ShellPermissionParser]; if the OEM dump has no usable runtime block the
     * PackageManager requestedPermissionsFlags value is used instead of reporting
     * "no permission information".
     */
    suspend fun loadPermissionStatesDetailed(
        context: Context,
        packageName: String,
    ): PermissionLoad = withContext(Dispatchers.IO) {
        if (!safePackage.matches(packageName)) {
            return@withContext PermissionLoad(emptyList(), "包名无效")
        }
        val pm = context.packageManager
        val permissions = requestedDangerousPermissions(pm, packageName)
        if (permissions.isEmpty()) {
            // A genuine Shizuku target app may declare no Android runtime
            // permissions; keep it in the list and show a neutral detail page.
            return@withContext PermissionLoad(emptyList(), null)
        }
        val dump = if (AdbSessionManager.isConnected()) {
            runCatching { AdbSessionManager.execute("dumpsys package $packageName") }.getOrDefault("")
        } else {
            ""
        }
        val parsed = ShellPermissionParser.parseGrantedStates(dump)
        val local = localPermissionStates(pm, packageName, permissions)
        val fromDump = permissions.any { parsed.containsKey(it) }
        val states = permissions.map { permission ->
            val localGranted = local.firstOrNull { it.first == permission }?.second ?: false
            PermissionState(
                permission = permission,
                label = permissionLabel(pm, permission),
                granted = parsed[permission] ?: localGranted,
            )
        }
        PermissionLoad(states = states, fromDump = fromDump)
    }

    suspend fun loadPermissionStates(context: Context, packageName: String): List<PermissionState> =
        loadPermissionStatesDetailed(context, packageName).states

    /**
     * Runs `pm grant/revoke --user 0`; some OEM builds (including several HarmonyOS
     * versions) reject `--user 0`, so retry without the argument before failing.
     */
    private suspend fun executePmCommand(
        action: String,
        packageName: String,
        permission: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        val commands = listOf(
            "pm $action --user 0 $packageName $permission",
            "pm $action $packageName $permission",
        )
        var lastError = "pm $action 执行失败"
        for (command in commands) {
            val execution = runCatching {
                AdbSessionManager.executeStreamingWithExit(command) { _, _ -> }
            }.getOrElse { error ->
                lastError = error.message ?: "ADB Shell 命令执行失败"
                break
            }
            val combined = (execution.stdout + execution.stderr).trim()
            val lower = combined.lowercase(Locale.ROOT)
            val failed = (execution.exitCode != null && execution.exitCode != 0) ||
                lower.contains("exception") || lower.contains("error") ||
                lower.contains("failure") || lower.contains("not change") ||
                lower.contains("operation not allowed") || lower.contains("permission denial")
            if (!failed) return@withContext Result.success(combined)
            lastError = combined.ifBlank { "pm $action 执行失败（退出码 ${execution.exitCode ?: "未知"}）" }
            val retryable = lower.contains("unknown option") || lower.contains("unknown argument") ||
                lower.contains("not supported") || lower.contains("invalid argument")
            if (!retryable) break
        }
        Result.failure(IllegalStateException(lastError))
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
        val result = runCatching {
            executePmCommand(action, packageName, permission).getOrThrow()
            // Read the real system state back instead of trusting the command's silence.
            val after = loadPermissionStatesDetailed(context, packageName)
            val state = after.states.firstOrNull { it.permission == permission }
                ?: error(after.error ?: "系统未返回 $permission 的授权状态")
            val grantedNow = state.granted
            recordPackages(context, packageName, after.states.any { it.granted })
            ShellMonitor.log(
                if (grant) "申请权限 $permission -> ${if (grantedNow) "已授予" else "未授予"}"
                else "撤销权限 $permission -> ${if (!grantedNow) "已撤销" else "仍已授予"}",
                packageName = packageName,
                kind = "PERM",
            )
            if (grantedNow != grant) error("权限状态未改变（当前 granted=$grantedNow）")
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