package com.sukisu.nova.adb

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Six-layer Shizuku / Shell target detector.
 *
 * Detection order (stops at the first layer that proves the app talks to Shizuku):
 *  1. manifest Shizuku permissions
 *  2. Activity / Service / Receiver / Provider class names
 *  3. ContentProvider authority ending in `.shizuku`
 *  4. meta-data keys / values
 *  5. strings in every classes*.dex of the base + split APKs (+ readable dynamic dex)
 *  6. permanent behaviour record / manual whitelist
 *
 * Results are cached by package name + versionCode; a package is only rescanned
 * after it is installed, updated or removed. All I/O happens on Dispatchers.IO.
 */
enum class ShellAppCategory { STELLAR, SHIZUKU }

object ShellTargetScanner {
    private const val TAG = "ShellTargetScanner"
    private const val PREFS = "saltfish_shell_target_scan"
    private const val KEY_CACHE = "cache_v2"
    private const val KEY_HISTORY = "ever_authorized"
    private const val KEY_MANUAL = "manual_added"
    private const val KEY_IGNORED = "removed_ignored"
    private const val MAX_CACHE_ENTRIES = 900

    data class ScanResult(
        val matched: Boolean,
        val reasons: List<String>,
        val isManual: Boolean = false,
        val isHistory: Boolean = false,
    )

    private data class Cached(val versionCode: Long, val matched: Boolean, val reasons: List<String>)

    private data class DexResult(val shizuku: Boolean, val thirdPartySdk: Boolean)

    private class DexState {
        var shizuku = false
        var thirdPartySdk = false
    }

    private const val STELLAR_META_KEY = "roro.stellar.permissions"
    private const val STELLAR_PERMISSION = "stellar"
    private const val SHIZUKU_V3_META_KEY = "moe.shizuku.client.V3_SUPPORT"
    private val SHIZUKU_PERMISSION_PREFIX = "moe.shizuku."
    private val SHIZUKU_PERMISSIONS = setOf(
        "moe.shizuku.manager.permission.API_V23",
        "moe.shizuku.manager.permission.API",
    )
    private val SHIZUKU_DEX_MARKERS = listOf(
        "moe/shizuku/",
        "rikka/shizuku/",
        "moe.shizuku.manager",
        "moe.shizuku.privileged.api",
    ).map { it.toByteArray(Charsets.UTF_8) }
    private val THIRD_PARTY_MARKERS = listOf(
        "com/tencent/",
        "com/alipay/",
        "com/bytedance/",
        "com/google/",
        "okhttp3/",
        "retrofit2/",
        "com/facebook/",
        "org/apache/",
    ).map { it.toByteArray(Charsets.UTF_8) }
    private val MAX_MARKER_SIZE = (SHIZUKU_DEX_MARKERS + THIRD_PARTY_MARKERS).maxOf { it.size }
    private val GAME_PACKAGE = Regex("(^|[._-])(game|games|youxi|yx)($|[._-])")
    // Optional system-app scans only need a bounded dex sample: pure system preloads are
    // ignored unless they also ship a third-party SDK, and capping keeps the first scan
    // from pinning every core on the phone for minutes.
    private const val SYSTEM_DEX_BUDGET_BYTES = 24L * 1024 * 1024
    private const val USER_DEX_BUDGET_BYTES = 64L * 1024 * 1024

    private val lock = Any()

    /** True while a scan is running; the ADB keepalive skips its echo probe in that window. */
    @Volatile
    var isScanning: Boolean = false
        private set

    suspend fun scan(
        context: Context,
        installed: List<PackageInfo>,
        includeSystem: Boolean,
    ): Map<String, ScanResult> {
        isScanning = true
        return try {
            scanInternal(context, installed, includeSystem)
        } finally {
            isScanning = false
        }
    }

    private suspend fun scanInternal(
        context: Context,
        installed: List<PackageInfo>,
        includeSystem: Boolean,
    ): Map<String, ScanResult> = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        migrateLegacyGrants(context, prefs)
        val cache = loadCache(prefs)
        val history = prefs.getStringSet(KEY_HISTORY, emptySet()).orEmpty()
        val manual = prefs.getStringSet(KEY_MANUAL, emptySet()).orEmpty()
        val ignored = prefs.getStringSet(KEY_IGNORED, emptySet()).orEmpty()
        val changed = ConcurrentHashMap<String, Cached>()
        val semaphore = Semaphore(2)

        val pairs = coroutineScope {
            installed.map { pkg ->
                async {
                    semaphore.withPermit {
                        val info = pkg.applicationInfo ?: return@withPermit null
                        val packageName = info.packageName
                        if (packageName == context.packageName) return@withPermit null
                        if (isManagerPackage(pkg)) return@withPermit null
                        val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        if (system && !includeSystem) return@withPermit null
                        if (packageName in ignored) return@withPermit null
                        val isManual = packageName in manual
                        val isHistory = packageName in history
                        // Skip games before any DEX scanning so the automatic app list opens fast.
                        if (isGameApp(info) && !isManual && !isHistory) return@withPermit null

                        val versionCode = versionCodeOf(pkg)
                        val cached = cache[packageName]?.takeIf { it.versionCode == versionCode }
                        val detection = if (cached != null) {
                            ScanResult(cached.matched, cached.reasons)
                        } else {
                            val fresh = detectPackage(pkg, info, system)
                            changed[packageName] = Cached(versionCode, fresh.matched, fresh.reasons)
                            fresh
                        }

                        val reasons = detection.reasons.toMutableList()
                        if (isManual && "手动添加" !in reasons) reasons.add("手动添加")
                        if (isHistory && "历史授权" !in reasons) reasons.add("历史授权")
                        val result = when {
                            isManual || isHistory -> ScanResult(true, reasons, isManual, isHistory)
                            detection.matched -> ScanResult(true, reasons)
                            else -> null
                        } ?: return@withPermit null
                        packageName to result
                    }
                }
            }.awaitAll().filterNotNull()
        }
        if (changed.isNotEmpty()) saveCache(prefs, cache, changed)
        pairs.toMap()
    }

    private fun versionCodeOf(pkg: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkg.longVersionCode else pkg.versionCode.toLong()

    /** Fast manifest-only detection identical in spirit to Stellar's ApplicationQueryHelper. */
    fun quickReasons(pkg: PackageInfo): List<String> {
        val info = pkg.applicationInfo ?: return emptyList()
        return runCatching { manifestReasons(pkg, info) }.getOrDefault(emptyList())
    }

    private fun manifestReasons(pkg: PackageInfo, info: ApplicationInfo): List<String> {
        val reasons = mutableListOf<String>()
        val permissions = pkg.requestedPermissions.orEmpty()
        if (permissions.any { it in SHIZUKU_PERMISSIONS || it.startsWith(SHIZUKU_PERMISSION_PREFIX) }) {
            reasons.add("清单权限")
        }

        val componentNames = ArrayList<String>()
        pkg.activities?.forEach { it.name?.let(componentNames::add) }
        pkg.services?.forEach { it.name?.let(componentNames::add) }
        pkg.receivers?.forEach { it.name?.let(componentNames::add) }
        pkg.providers?.forEach { provider ->
            provider.name?.let(componentNames::add)
            provider.authority?.split(';')?.forEach { authority ->
                if (authority.trim().endsWith(".shizuku", ignoreCase = true) && "Provider" !in reasons) {
                    reasons.add("Provider")
                }
            }
        }
        if (componentNames.any { name ->
                val lower = name.lowercase(Locale.ROOT)
                lower.contains("shizuku") || lower.contains("rikka.shizuku")
            }
        ) {
            reasons.add("组件")
        }

        val metaHit = metaContainsShizuku(info.metaData) ||
            pkg.activities?.any { metaContainsShizuku(it.metaData) } == true ||
            pkg.services?.any { metaContainsShizuku(it.metaData) } == true ||
            pkg.receivers?.any { metaContainsShizuku(it.metaData) } == true ||
            pkg.providers?.any { metaContainsShizuku(it.metaData) } == true
        if (metaHit) reasons.add("元数据")

        // Stellar native integration: meta-data roro.stellar.permissions=stellar
        // or provider authority <package>.stellar.
        if (isStellarPackage(pkg, info)) reasons.add("Stellar 兼容")
        return reasons.distinct()
    }

    /** Fast manifest-only check (no DEX scan) for a package that requested Shell. */
    fun manifestReasons(context: Context, packageName: String): List<String> {
        val flags = android.content.pm.PackageManager.GET_PERMISSIONS or
            android.content.pm.PackageManager.GET_ACTIVITIES or
            android.content.pm.PackageManager.GET_SERVICES or
            android.content.pm.PackageManager.GET_RECEIVERS or
            android.content.pm.PackageManager.GET_PROVIDERS or
            android.content.pm.PackageManager.GET_META_DATA
        val pkg = runCatching { context.packageManager.getPackageInfo(packageName, flags) }.getOrNull()
            ?: return emptyList()
        val info = pkg.applicationInfo ?: return emptyList()
        return manifestReasons(pkg, info)
    }

    fun isGamePackage(context: Context, packageName: String): Boolean {
        val info = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.getOrNull()
            ?: return false
        return isGameApp(info) || GAME_PACKAGE.containsMatchIn(packageName.lowercase(Locale.ROOT))
    }

    private fun detectPackage(pkg: PackageInfo, info: ApplicationInfo, isSystem: Boolean): ScanResult {
        val reasons = manifestReasons(pkg, info).toMutableList()
        if (reasons.isNotEmpty()) return ScanResult(true, reasons)

        val dex = scanDex(info)
        if (dex.shizuku) {
            val pureSystemPreload = isSystem &&
                (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0 &&
                !dex.thirdPartySdk
            if (!pureSystemPreload) {
                reasons.add("DEX")
                return ScanResult(true, reasons)
            }
        }
        return ScanResult(false, emptyList())
    }

    private fun isStellarPackage(pkg: PackageInfo, info: ApplicationInfo): Boolean {
        return runCatching {
            val declared = info.metaData?.get(STELLAR_META_KEY)?.toString().orEmpty()
            if (declared.split(",").map { it.trim() }.any { it == STELLAR_PERMISSION || it == "follow_stellar_startup" }) return true
            val authority = pkg.providers?.flatMap { provider ->
                provider.authority?.split(';').orEmpty()
            }.orEmpty()
            authority.any { it.trim() == "${pkg.packageName}.stellar" }
        }.getOrDefault(false)
    }

    private fun isShizukuPackage(pkg: PackageInfo, info: ApplicationInfo): Boolean {
        val meta = info.metaData
        val v3 = meta?.get(SHIZUKU_V3_META_KEY)?.toString()
        if (v3.equals("true", ignoreCase = true)) return true
        val authority = pkg.providers?.flatMap { provider ->
            provider.authority?.split(';').orEmpty()
        }.orEmpty()
        if (authority.any { it.trim() == "${pkg.packageName}.shizuku" }) return true
        return pkg.requestedPermissions.orEmpty().any {
            it == "moe.shizuku.manager.permission.API_V23" || it == "moe.shizuku.manager.permission.API"
        }
    }

    /**
     * Matches Stellar's Authorized Apps classification:
     * Stellar-native integrations go to "Stellar 应用"; everything else that
     * declares Shizuku / Shell dependency goes to "Shizuku 兼容应用".
     */
    fun categoryOf(packageName: String, context: Context): ShellAppCategory {
        val flags = android.content.pm.PackageManager.GET_PERMISSIONS or
            android.content.pm.PackageManager.GET_PROVIDERS or
            android.content.pm.PackageManager.GET_META_DATA
        val pkg = runCatching { context.packageManager.getPackageInfo(packageName, flags) }.getOrNull()
            ?: return ShellAppCategory.SHIZUKU
        val info = pkg.applicationInfo ?: return ShellAppCategory.SHIZUKU
        return if (isStellarPackage(pkg, info)) ShellAppCategory.STELLAR else ShellAppCategory.SHIZUKU
    }

    /** Excludes the Shizuku manager itself, like Stellar's server does. */
    fun isManagerPackage(pkg: PackageInfo): Boolean {
        val permissions = pkg.requestedPermissions.orEmpty()
        return permissions.any { it == "moe.shizuku.manager.permission.API_V23" } &&
            pkg.packageName in setOf("moe.shizuku.privileged.api", "moe.shizuku.manager")
    }

    private fun metaContainsShizuku(meta: Bundle?): Boolean {
        if (meta == null) return false
        return runCatching {
            meta.keySet().any { key ->
                if (key.contains("shizuku", ignoreCase = true)) return@any true
                val value = runCatching { meta.get(key) }.getOrNull()?.toString().orEmpty()
                val lower = value.lowercase(Locale.ROOT)
                lower.contains("shizuku") || lower.contains("moe.shizuku") || lower.contains("rikka.shizuku")
            }
        }.getOrDefault(false)
    }

    private fun isGameApp(info: ApplicationInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            info.category == ApplicationInfo.CATEGORY_GAME
        ) return true
        val pkg = info.packageName.lowercase(Locale.ROOT)
        if (GAME_PACKAGE.containsMatchIn(pkg)) return true
        val meta = info.metaData ?: return false
        if (runCatching { meta.getBoolean("isGame", false) }.getOrDefault(false)) return true
        return runCatching {
            meta.keySet().any { it.contains("game", ignoreCase = true) }
        }.getOrDefault(false)
    }

    private fun scanDex(info: ApplicationInfo): DexResult {
        val state = DexState()
        val paths = LinkedHashSet<String>()
        info.sourceDir?.let(paths::add)
        info.publicSourceDir?.let(paths::add)
        info.splitSourceDirs?.forEach { it?.let(paths::add) }
        info.splitPublicSourceDirs?.forEach { it?.let(paths::add) }
        // Readable dynamic dex drop locations (other apps' private dirs are not readable).
        runCatching {
            val dataDir = File(info.dataDir.orEmpty())
            if (dataDir.canRead()) {
                dataDir.listFiles()?.forEach { dir ->
                    if (dir.isDirectory && dir.name in setOf("files", "code_cache", "cache")) {
                        dir.listFiles()?.forEach { file ->
                            if (file.isFile && file.name.endsWith(".dex", ignoreCase = true)) {
                                paths.add(file.absolutePath)
                            }
                        }
                    }
                }
            }
        }
        val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        var budget = if (system) SYSTEM_DEX_BUDGET_BYTES else USER_DEX_BUDGET_BYTES
        for (path in paths) {
            if (budget == 0L) break
            if (path.isBlank()) continue
            val file = File(path)
            if (!file.isFile || !file.canRead()) continue
            if (file.name.endsWith(".dex", ignoreCase = true)) {
                runCatching {
                    BufferedInputStream(FileInputStream(file)).use { input ->
                        val scanned = scanStream(input, state, system, budget)
                        if (budget > 0L) budget = (budget - scanned).coerceAtLeast(0L)
                    }
                }
            } else {
                val scanned = scanZipDex(file, state, system, budget)
                if (budget > 0L) budget = (budget - scanned).coerceAtLeast(0L)
            }
            if (state.shizuku && (!system || state.thirdPartySdk)) break
        }
        return DexResult(state.shizuku, state.thirdPartySdk)
    }

    /**
     * Reads only `classes*.dex` entries straight from the APK central directory. The old
     * ZipInputStream path walked every resource/asset entry of the archive, which made the
     * first scan of a large app (and the optional system-app list) take many seconds per
     * package and pegged the CPU long enough to starve the ADB health check.
     *
     * Returns the number of decompressed dex bytes scanned.
     */
    private fun scanZipDex(
        file: File,
        state: DexState,
        needThirdParty: Boolean,
        maxBytes: Long,
    ): Long {
        var scanned = 0L
        val viaZipFile = runCatching {
            ZipFile(file).use { zip ->
                val entries = zip.entries().toList()
                    .filter {
                        val name = it.name.orEmpty()
                        name.startsWith("classes") && name.endsWith(".dex", ignoreCase = true)
                    }
                    .sortedBy { it.name }
                for (entry in entries) {
                    if (state.shizuku && (!needThirdParty || state.thirdPartySdk)) break
                    val remaining = if (maxBytes > 0L) maxBytes - scanned else Long.MAX_VALUE
                    if (remaining <= 0L) break
                    val read = runCatching {
                        zip.getInputStream(entry).use { scanStream(it, state, needThirdParty, remaining) }
                    }.getOrDefault(0L)
                    scanned += read
                }
            }
        }
        if (viaZipFile.isSuccess) return scanned
        Log.v(TAG, "ZipFile scan failed for ${file.name}, falling back: ${viaZipFile.exceptionOrNull()?.message}")
        runCatching {
            ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.orEmpty()
                    if (!name.startsWith("classes") || !name.endsWith(".dex", ignoreCase = true)) continue
                    val remaining = if (maxBytes > 0L) maxBytes - scanned else Long.MAX_VALUE
                    if (remaining <= 0L) break
                    scanned += scanStream(zip, state, needThirdParty, remaining)
                    if (state.shizuku && (!needThirdParty || state.thirdPartySdk)) break
                }
            }
        }.onFailure { Log.v(TAG, "Unable to scan dex in ${file.name}: ${it.message}") }
        return scanned
    }

    /**
     * Scans a dex byte stream and returns the number of bytes read. A positive [maxBytes]
     * bounds how much of one package is inspected during the optional system-app scan.
     */
    private fun scanStream(
        input: InputStream,
        state: DexState,
        needThirdParty: Boolean,
        maxBytes: Long = Long.MAX_VALUE,
    ): Long {
        val buffer = ByteArray(64 * 1024)
        var tail = ByteArray(0)
        var total = 0L
        while (total < maxBytes) {
            val want = minOf(buffer.size.toLong(), maxBytes - total).toInt()
            val read = input.read(buffer, 0, want)
            if (read <= 0) break
            total += read
            val window = if (tail.isEmpty()) buffer.copyOf(read) else ByteArray(tail.size + read).also {
                tail.copyInto(it, 0)
                buffer.copyInto(it, tail.size, 0, read)
            }
            if (!state.shizuku && containsAny(window, SHIZUKU_DEX_MARKERS)) state.shizuku = true
            if (needThirdParty && !state.thirdPartySdk && containsAny(window, THIRD_PARTY_MARKERS)) {
                state.thirdPartySdk = true
            }
            if (state.shizuku && (!needThirdParty || state.thirdPartySdk)) return total
            val keep = minOf(window.size, MAX_MARKER_SIZE - 1)
            tail = window.copyOfRange(window.size - keep, window.size)
        }
        return total
    }

    private fun containsAny(data: ByteArray, patterns: List<ByteArray>): Boolean {
        for (pattern in patterns) {
            if (pattern.isEmpty() || data.size < pattern.size) continue
            outer@ for (i in 0..(data.size - pattern.size)) {
                for (j in pattern.indices) {
                    if (data[i + j] != pattern[j]) continue@outer
                }
                return true
            }
        }
        return false
    }

    private fun loadCache(prefs: android.content.SharedPreferences): MutableMap<String, Cached> {
        val cache = HashMap<String, Cached>()
        val raw = prefs.getString(KEY_CACHE, null) ?: return cache
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val item = obj.optJSONObject(key) ?: continue
                val reasonsArray = item.optJSONArray("reasons")
                val reasons = buildList {
                    if (reasonsArray != null) {
                        for (i in 0 until reasonsArray.length()) {
                            reasonsArray.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                }
                cache[key] = Cached(
                    versionCode = item.optLong("v", Long.MIN_VALUE),
                    matched = item.optBoolean("m", false),
                    reasons = reasons,
                )
            }
        }.onFailure { Log.v(TAG, "Cache reset: ${it.message}") }
        return cache
    }

    private fun saveCache(
        prefs: android.content.SharedPreferences,
        cache: MutableMap<String, Cached>,
        changed: Map<String, Cached>,
    ) {
        synchronized(lock) {
            cache.putAll(changed)
            if (cache.size > MAX_CACHE_ENTRIES) {
                val trimmed = cache.entries.sortedByDescending { it.key }.take(MAX_CACHE_ENTRIES)
                cache.clear()
                trimmed.forEach { (key, value) -> cache[key] = value }
            }
            val obj = JSONObject()
            cache.forEach { (key, value) ->
                obj.put(key, JSONObject().apply {
                    put("v", value.versionCode)
                    put("m", value.matched)
                    put("reasons", JSONArray(value.reasons))
                })
            }
            prefs.edit().putString(KEY_CACHE, obj.toString()).apply()
        }
    }

    private fun migrateLegacyGrants(context: Context, prefs: android.content.SharedPreferences) {
        val legacy = context.getSharedPreferences("saltfish_shell_permissions", Context.MODE_PRIVATE)
            .getStringSet("granted_packages", emptySet()).orEmpty()
        if (legacy.isEmpty()) return
        val current = prefs.getStringSet(KEY_HISTORY, emptySet()).orEmpty().toMutableSet()
        if (current.addAll(legacy)) {
            prefs.edit().putStringSet(KEY_HISTORY, current).apply()
        }
    }

    /** Packages the user already added or authorized, plus a new active request. */
    fun trackedPackages(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val result = linkedSetOf<String>()
        result += prefs.getStringSet(KEY_HISTORY, emptySet()).orEmpty()
        result += prefs.getStringSet(KEY_MANUAL, emptySet()).orEmpty()
        val permissions = context.getSharedPreferences("saltfish_shell_permissions", Context.MODE_PRIVATE)
        result += permissions.getStringSet("granted_packages", emptySet()).orEmpty()
        result += permissions.getStringSet("approved_packages", emptySet()).orEmpty()
        return result
    }

    fun isManualCandidate(context: Context, packageName: String): Boolean =
        packageName in context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_MANUAL, emptySet()).orEmpty()

    fun removeFromTracked(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val manual = prefs.getStringSet(KEY_MANUAL, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        val history = prefs.getStringSet(KEY_HISTORY, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        val ignored = prefs.getStringSet(KEY_IGNORED, emptySet()).orEmpty().toMutableSet().apply { add(packageName) }
        prefs.edit().putStringSet(KEY_MANUAL, manual).putStringSet(KEY_HISTORY, history)
            .putStringSet(KEY_IGNORED, ignored).apply()
    }

    fun recordAuthorized(context: Context, packageName: String, grantedAny: Boolean) {
        if (!grantedAny) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_HISTORY, emptySet()).orEmpty().toMutableSet()
        if (current.add(packageName)) {
            prefs.edit().putStringSet(KEY_HISTORY, current).apply()
        }
    }

    fun addManualCandidate(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val manual = prefs.getStringSet(KEY_MANUAL, emptySet()).orEmpty().toMutableSet().apply { add(packageName) }
        val ignored = prefs.getStringSet(KEY_IGNORED, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        prefs.edit().putStringSet(KEY_MANUAL, manual).putStringSet(KEY_IGNORED, ignored).apply()
    }

    fun removeCandidate(context: Context, packageName: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val manual = prefs.getStringSet(KEY_MANUAL, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        val history = prefs.getStringSet(KEY_HISTORY, emptySet()).orEmpty().toMutableSet().apply { remove(packageName) }
        val ignored = prefs.getStringSet(KEY_IGNORED, emptySet()).orEmpty().toMutableSet().apply { add(packageName) }
        prefs.edit()
            .putStringSet(KEY_MANUAL, manual)
            .putStringSet(KEY_HISTORY, history)
            .putStringSet(KEY_IGNORED, ignored)
            .apply()
    }

    fun clearCache(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_CACHE).apply()
    }
}