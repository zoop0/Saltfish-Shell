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
        val category: ShellAppCategory = ShellAppCategory.SHIZUKU,
        val decision: Int = 0,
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
        val special: Boolean = false,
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
    private const val KEY_APPROVED = "approved_packages"
    private const val KEY_DENIED = "denied_packages"
    private val safePackage = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val safePermission = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val dangerousCache = ConcurrentHashMap<String, Boolean>()
    private val labelCache = ConcurrentHashMap<String, String>()

    private data class SpecialAccessSpec(
        val permission: String,
        val op: String?,
        val label: String,
        val pmGrant: Boolean = false,
    )

    // 特殊访问权限无法用普通运行时权限的 pm grant/revoke 覆盖（有些甚至不在
    // requestedPermissionsFlags 里显示），需要 appops 或开发权限授权并真实回读。
    private val SPECIAL_ACCESS = listOf(
        SpecialAccessSpec("android.permission.WRITE_SECURE_SETTINGS", null, "修改安全设置（WRITE_SECURE_SETTINGS）", pmGrant = true),
        SpecialAccessSpec("android.permission.WRITE_SETTINGS", "WRITE_SETTINGS", "修改系统设置（WRITE_SETTINGS）", pmGrant = false),
        SpecialAccessSpec("android.permission.PACKAGE_USAGE_STATS", "GET_USAGE_STATS", "使用情况访问"),
        SpecialAccessSpec("android.permission.MANAGE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE", "所有文件访问"),
        SpecialAccessSpec("android.permission.SYSTEM_ALERT_WINDOW", "SYSTEM_ALERT_WINDOW", "悬浮窗"),
        SpecialAccessSpec("android.permission.REQUEST_INSTALL_PACKAGES", "REQUEST_INSTALL_PACKAGES", "安装未知应用"),
        SpecialAccessSpec("android.permission.SCHEDULE_EXACT_ALARM", "SCHEDULE_EXACT_ALARM", "精确闹钟"),
        SpecialAccessSpec("android.permission.ACCESS_NOTIFICATION_POLICY", "ACCESS_NOTIFICATIONS", "勿扰模式访问"),
    )
    private val specialByPermission = SPECIAL_ACCESS.associateBy { it.permission }

    private val latinTransliterator: Transliterator? by lazy {
        runCatching { Transliterator.getInstance("Han-Latin; Latin-ASCII") }.getOrNull()
    }

    fun approvedPackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_APPROVED, emptySet()).orEmpty()

    fun authorizedPackages(context: Context): Set<String> =
        approvedPackages(context) + context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PACKAGES, emptySet()).orEmpty()

    fun authorizedPackageCount(context: Context): Int = authorizedPackages(context).size

    fun deniedPackages(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_DENIED, emptySet()).orEmpty()

    /** 0 = 询问，1 = 允许，2 = 拒绝 */
    fun decisionFor(context: Context, packageName: String): Int {
        if (packageName in approvedPackages(context) || packageName in authorizedPackages(context)) return 1
        if (packageName in deniedPackages(context)) return 2
        return 0
    }

    fun setDecision(context: Context, packageName: String, decision: Int) {
        if (!safePackage.matches(packageName)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val approved = prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty().toMutableSet()
        val denied = prefs.getStringSet(KEY_DENIED, emptySet()).orEmpty().toMutableSet()
        val granted = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toMutableSet()
        when (decision) {
            1 -> {
                approved.add(packageName)
                denied.remove(packageName)
            }
            2 -> {
                approved.remove(packageName)
                denied.add(packageName)
                granted.remove(packageName)
            }
            else -> {
                approved.remove(packageName)
                denied.remove(packageName)
                granted.remove(packageName)
            }
        }
        prefs.edit()
            .putStringSet(KEY_APPROVED, approved)
            .putStringSet(KEY_DENIED, denied)
            .putStringSet(KEY_PACKAGES, granted)
            .apply()
        if (decision != 0) ShellRequestStore.remove(context, packageName)
    }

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

    /** True while the tracked management list is loading; keepalive probes pause. */
    @Volatile
    var isListing: Boolean = false
        private set

    /** True while pm grant/revoke + readback is in progress; keepalive probes pause so授权过程不被打断. */
    @Volatile
    var isMutating: Boolean = false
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

    /**
     * Auto-discovery model (same behavior as Stellar's Authorized Apps page):
     * enumerate installed apps, detect Shizuku/Stellar/Shell declarations, and
     * list matches without requiring the user to press "添加". Runtime Android
     * permissions are no longer forced here; authorization is the simple
     * 询问 / 允许 / 拒绝 decision.
     */
    private suspend fun listAppsInternal(
        context: Context,
        includeSystem: Boolean = false,
    ): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val installed = runCatching { pm.getInstalledPackages(PACKAGE_FLAGS) }.getOrElse { emptyList() }
        // Stellar 式快速自动检测：只读清单里的元数据 / Provider / 权限声明，
        // 不做耗时 DEX 扫描，避免个别异常包导致整页检测结果被清空。
        val scanResults = installed.mapNotNull { pkg ->
            val info = pkg.applicationInfo ?: return@mapNotNull null
            if (info.packageName == context.packageName) return@mapNotNull null
            val reasons = ShellTargetScanner.quickReasons(pkg)
            if (reasons.isEmpty()) return@mapNotNull null
            info.packageName to ShellTargetScanner.ScanResult(matched = true, reasons = reasons)
        }.toMap()
        val pkgMap = installed.associateBy { it.packageName }
        val tracked = linkedSetOf<String>()
        tracked += scanResults.keys
        tracked += ShellTargetScanner.trackedPackages(context)
        tracked += ShellRequestStore.pendingPackages(context)
        tracked += approvedPackages(context)
        tracked += authorizedPackages(context)
        tracked += deniedPackages(context)

        tracked.mapNotNull { packageName ->
            if (packageName == context.packageName) return@mapNotNull null
            val pkg = pkgMap[packageName]
                ?: runCatching { pm.getPackageInfo(packageName, PACKAGE_FLAGS) }.getOrNull()
                ?: return@mapNotNull null
            val info = pkg.applicationInfo ?: return@mapNotNull null
            val isSystem = isSystemApp(info)
            if (!includeSystem && isSystem) return@mapNotNull null
            val manifestReasons = ShellTargetScanner.manifestReasons(context, packageName)
            val scanReasons = scanResults[packageName]?.reasons.orEmpty()
            val reasons = mutableListOf<String>()
            if (scanReasons.isNotEmpty()) reasons.add("自动检测")
            if (packageName in ShellRequestStore.pendingPackages(context)) reasons.add("主动申请")
            if (packageName in approvedPackages(context) || packageName in authorizedPackages(context)) {
                reasons.add("已授权")
            }
            if (packageName in deniedPackages(context)) reasons.add("已拒绝")
            if (ShellTargetScanner.isManualCandidate(context, packageName)) reasons.add("手动添加")
            reasons.addAll(scanReasons)
            reasons.addAll(manifestReasons)
            val dangerous = dangerousPermissions(pm, pkg)
            val special = requestedSpecialSpecs(pm, pkg)
            val managedPermissions = dangerous + special.map { it.permission }
            val label = appLabel(pm, info).ifBlank { info.packageName }
            val flags: IntArray = pkg.requestedPermissionsFlags ?: IntArray(0)
            val raw = pkg.requestedPermissions.orEmpty()
            val granted = managedPermissions.count { permission ->
                val index = raw.indexOf(permission)
                index >= 0 && index < flags.size &&
                    (flags[index] and REQUESTED_PERMISSION_GRANTED_FLAG) != 0
            }
            val decision = decisionFor(context, packageName)
            AppItem(
                packageName = packageName,
                label = label,
                isSystem = isSystem,
                requiredPermissionCount = managedPermissions.size,
                grantedPermissionCount = granted,
                sortLetter = sortLetterFor(label),
                reasons = reasons.distinct().ifEmpty { listOf("Shell 目标") },
                category = ShellTargetScanner.categoryOf(packageName, context),
                decision = decision,
            )
        }.sortedWith(
            compareBy(
                { it.category.ordinal },
                { when (it.decision) { 1 -> 0; 2 -> 2; else -> 1 } },
                { it.label.lowercase(Locale.ROOT) },
                { it.packageName },
            ),
        )
    }

    /** Pending requests shown at the very top of the Shell permissions page. */
    suspend fun pendingRequestItems(context: Context): List<AppItem> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        ShellRequestStore.pending(context).mapNotNull { request ->
            val packageName = request.packageName
            if (packageName == context.packageName) return@mapNotNull null
            val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
                ?: return@mapNotNull null
            val pkg = runCatching { pm.getPackageInfo(packageName, PACKAGE_FLAGS) }.getOrNull()
            val label = appLabel(pm, info).ifBlank { packageName }
            val reasons = mutableListOf("主动申请")
            reasons += ShellTargetScanner.manifestReasons(context, packageName)
            AppItem(
                packageName = packageName,
                label = label,
                isSystem = isSystemApp(info),
                requiredPermissionCount = pkg?.let { dangerousPermissions(pm, it).size + requestedSpecialSpecs(pm, it).size } ?: 0,
                grantedPermissionCount = 0,
                sortLetter = sortLetterFor(label),
                reasons = reasons.distinct(),
            )
        }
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

    /**
     * Manually add a package only after verifying its manifest asks for Shell /
     * Shizuku; returns a user-facing error message or null when accepted.
     */
    fun addManualCandidate(context: Context, packageName: String): String? {
        val pkg = packageName.trim()
        if (!safePackage.matches(pkg)) return "包名格式不正确"
        if (pkg == context.packageName) return "不能添加 Saltfish Shell 自身"
        val exists = runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess
        if (!exists) return "应用未安装"
        val reasons = ShellTargetScanner.manifestReasons(context, pkg)
        if (reasons.isEmpty()) {
            return "该应用清单未声明 Shizuku / Shell 依赖，已过滤，不加入管理列表"
        }
        ShellTargetScanner.addManualCandidate(context, pkg)
        ShellRequestStore.remove(context, pkg)
        return null
    }

    /** Allow a pending request: move it to approved + management list. */
    fun approveRequest(context: Context, packageName: String) {
        if (!safePackage.matches(packageName)) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val approved = prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty().toMutableSet().apply { add(packageName) }
        prefs.edit().putStringSet(KEY_APPROVED, approved).apply()
        ShellTargetScanner.addManualCandidate(context, packageName)
        ShellTargetScanner.recordAuthorized(context, packageName, true)
        ShellRequestStore.remove(context, packageName)
    }

    fun denyRequest(context: Context, packageName: String) {
        ShellRequestStore.remove(context, packageName)
    }

    fun removeCandidate(context: Context, packageName: String) {
        ShellTargetScanner.removeFromTracked(context, packageName)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val approved = prefs.getStringSet(KEY_APPROVED, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        val granted = prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        prefs.edit().putStringSet(KEY_APPROVED, approved).putStringSet(KEY_PACKAGES, granted).apply()
        ShellRequestStore.remove(context, packageName)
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

    private fun requestedSpecialSpecs(pm: PackageManager, pkg: PackageInfo): List<SpecialAccessSpec> =
        pkg.requestedPermissions.orEmpty()
            .distinct()
            .mapNotNull { permission ->
                specialByPermission[permission]?.takeUnless { isDangerousPermission(pm, permission) }
            }

    private fun requestedSpecialSpecs(pm: PackageManager, packageName: String): List<SpecialAccessSpec> {
        val info = runCatching {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        }.getOrNull() ?: return emptyList()
        return requestedSpecialSpecs(pm, info)
    }

    private suspend fun shellOutput(command: String): String =
        runCatching { AdbSessionManager.execute("$command 2>&1") }.getOrDefault("")

    private fun appOpModeAllows(output: String, op: String): Boolean? {
        val trimmed = output.trim()
        if (trimmed.isEmpty() ||
            trimmed.contains("Unknown operation", true) || trimmed.contains("unknown appop", true) ||
            trimmed.contains("Error:", true)
        ) return null
        if (trimmed.contains("No operations", true)) {
            // `cmd appops get` 没有历史记录时会打印默认模式；直接按默认模式判断，
            // 避免回退到 pm check-permission 得到与 appops 不一致的结果。
            val defaultMode = Regex("""Default mode:\s*(allow|ignore|deny|default|foreground|errored)""", RegexOption.IGNORE_CASE)
                .find(trimmed)?.groupValues?.getOrNull(1) ?: return null
            return defaultMode.equals("allow", true) || defaultMode.equals("foreground", true)
        }
        val normalizedOp = op.removePrefix("android:").uppercase(Locale.ROOT)
        // `cmd appops get` 实际打印 AppOpsManager.opToName() 的 simpleName（大写无前缀），
        // 例如 "GET_USAGE_STATS: allow"；部分 ROM 也可能打印带 android: 前缀的形式。
        val regex = Regex("""(?:android:)?([A-Za-z_]+):\s*(allow|ignore|deny|default|foreground|errored)""")
        for (line in trimmed.lineSequence()) {
            val match = regex.find(line) ?: continue
            if (match.groupValues[1].uppercase(Locale.ROOT) != normalizedOp) continue
            return match.groupValues[2].equals("allow", true)
        }
        return null
    }

    private suspend fun pmCheckPermission(packageName: String, permission: String): Boolean? {
        val output = shellOutput("pm check-permission $permission $packageName 0").trim().lowercase(Locale.ROOT)
        return when {
            output == "granted" || output.startsWith("granted") -> true
            output == "denied" || output.startsWith("denied") -> false
            else -> null
        }
    }

    private suspend fun dumpPermissionGranted(packageName: String, permission: String): Boolean? {
        val dump = shellOutput("dumpsys package $packageName")
        if (dump.isBlank()) return null
        var found = false
        val lineRegex = Regex("""^\s*${Regex.escape(permission)}\s*:\s*granted\s*=\s*(true|false)""")
        for (line in dump.lineSequence()) {
            if (!line.contains(permission)) continue
            val match = lineRegex.find(line) ?: continue
            found = true
            if (match.groupValues[1].equals("true", true)) return true
        }
        return if (found) false else null
    }

    /** Real readback for special access permissions from appops / pm / dumpsys. */
    private suspend fun querySpecialGranted(packageName: String, spec: SpecialAccessSpec): Boolean? {
        if (!AdbSessionManager.isConnected()) return null
        if (spec.op != null) {
            val appOp = appOpModeAllows(shellOutput("cmd appops get $packageName ${spec.op}"), spec.op)
            if (appOp != null) return appOp
        }
        val checked = pmCheckPermission(packageName, spec.permission)
        if (checked != null) return checked
        return dumpPermissionGranted(packageName, spec.permission)
    }

    private suspend fun grantSpecialPermission(
        packageName: String,
        spec: SpecialAccessSpec,
        grant: Boolean,
    ): Result<Boolean> {
        var commandError: String? = null
        if (spec.op != null) {
            val mode = if (grant) "allow" else "ignore"
            val out = shellOutput("cmd appops set $packageName ${spec.op} $mode")
            val lowerOut = out.lowercase(Locale.ROOT)
            if (lowerOut.contains("error") || lowerOut.contains("exception") || lowerOut.contains("unknown")) {
                commandError = out.trim()
            }
            var now = querySpecialGranted(packageName, spec)
            if (!grant && now == true) {
                // 部分 ROM 的 ignore 仍不生效时再补 deny。
                shellOutput("cmd appops set $packageName ${spec.op} deny")
                now = querySpecialGranted(packageName, spec)
            }
            if (grant && now != true && spec.pmGrant) {
                executePmCommand("grant", packageName, spec.permission).onFailure { commandError = it.message }
                now = querySpecialGranted(packageName, spec)
            }
            if (now == null) {
                // appops 不支持该操作时，最后退回开发权限的 pm grant/revoke。
                val action = if (grant) "grant" else "revoke"
                val pm = executePmCommand(action, packageName, spec.permission)
                pm.onFailure { commandError = it.message }
                now = querySpecialGranted(packageName, spec) ?: pmCheckPermission(packageName, spec.permission)
                    ?: dumpPermissionGranted(packageName, spec.permission)
            }
            if (now == null) {
                return Result.failure(IllegalStateException(commandError?.takeIf { it.isNotBlank() } ?: "无法读取 ${spec.permission} 的授权状态"))
            }
            if (now != grant) {
                return Result.failure(IllegalStateException(commandError?.takeIf { it.isNotBlank() } ?: "特殊访问权限未生效（当前 granted=$now）"))
            }
            return Result.success(now)
        }
        val action = if (grant) "grant" else "revoke"
        executePmCommand(action, packageName, spec.permission).onFailure { commandError = it.message }
        val now = querySpecialGranted(packageName, spec)
            ?: return Result.failure(IllegalStateException(commandError?.takeIf { it.isNotBlank() } ?: "无法读取 ${spec.permission} 的授权状态"))
        if (now != grant) {
            return Result.failure(IllegalStateException(commandError?.takeIf { it.isNotBlank() } ?: "特殊访问权限未生效（当前 granted=$now）"))
        }
        return Result.success(now)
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
        val dangerous = requestedDangerousPermissions(pm, packageName)
        val specialSpecs = requestedSpecialSpecs(pm, packageName)
        if (dangerous.isEmpty() && specialSpecs.isEmpty()) {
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
        val localPermissions = dangerous + specialSpecs.map { it.permission }
        val local = localPermissionStates(pm, packageName, localPermissions)
        val fromDump = dangerous.any { parsed.containsKey(it) }
        val states = mutableListOf<PermissionState>()
        for (permission in dangerous) {
            val localGranted = local.firstOrNull { it.first == permission }?.second ?: false
            states += PermissionState(
                permission = permission,
                label = permissionLabel(pm, permission),
                granted = parsed[permission] ?: localGranted,
            )
        }
        for (spec in specialSpecs) {
            val localGranted = local.firstOrNull { it.first == spec.permission }?.second ?: false
            val liveGranted = querySpecialGranted(packageName, spec)
            states += PermissionState(
                permission = spec.permission,
                label = spec.label,
                granted = liveGranted ?: localGranted,
                special = true,
            )
        }
        PermissionLoad(states = states, fromDump = fromDump || specialSpecs.isNotEmpty())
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
            // shell v2 通道被关闭时 exitCode 可能是 -1（未知），并不能说明 pm 命令失败；
            // 真正的结果以报错文本和随后 dumpsys 回读为准，避免授权成功却误报/误判掉线。
            val failed = (execution.exitCode != null && execution.exitCode >= 0 && execution.exitCode != 0) ||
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
    ): Result<Boolean> {
        isMutating = true
        return try {
            withContext(Dispatchers.IO) {
                if (!AdbSessionManager.isConnected()) {
                    return@withContext Result.failure(IllegalStateException("ADB Shell 会话未连接"))
                }
                if (!safePackage.matches(packageName) || !safePermission.matches(permission)) {
                    return@withContext Result.failure(IllegalArgumentException("包名或权限名无效"))
                }
                val specialSpec = specialByPermission[permission]
                val result = runCatching {
                    if (specialSpec != null) {
                        grantSpecialPermission(packageName, specialSpec, grant).getOrThrow()
                    } else {
                        val action = if (grant) "grant" else "revoke"
                        executePmCommand(action, packageName, permission).getOrThrow()
                    }
                    // 授权命令已真实执行成功，重置保活失败计数，避免授权与保活竞争导致误断连。
                    AdbSessionManager.markAlive()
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
        } finally {
            isMutating = false
        }
    }
}