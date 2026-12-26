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
object ShellTargetScanner {
    private const val TAG = "ShellTargetScanner"
    private const val PREFS = "saltfish_shell_target_scan"
    private const val KEY_CACHE = "cache_v1"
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

    private val lock = Any()

    suspend fun scan(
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
        val semaphore = Semaphore(4)

        val pairs = coroutineScope {
            installed.map { pkg ->
                async {
                    semaphore.withPermit {
                        val info = pkg.applicationInfo ?: return@withPermit null
                        val packageName = info.packageName
                        if (packageName == context.packageName) return@withPermit null
                        val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        if (system && !includeSystem) return@withPermit null
                        if (packageName in ignored) return@withPermit null

                        val versionCode = versionCodeOf(pkg)
                        val cached = cache[packageName]?.takeIf { it.versionCode == versionCode }
                        val detection = if (cached != null) {
                            ScanResult(cached.matched, cached.reasons)
                        } else {
                            val fresh = detectPackage(pkg, info, system)
                            changed[packageName] = Cached(versionCode, fresh.matched, fresh.reasons)
                            fresh
                        }

                        val isManual = packageName in manual
                        val isHistory = packageName in history
                        val reasons = detection.reasons.toMutableList()
                        if (isManual && "手动添加" !in reasons) reasons.add("手动添加")
                        if (isHistory && "历史授权" !in reasons) reasons.add("历史授权")
                        val result = when {
                            isManual || isHistory -> ScanResult(true, reasons, isManual, isHistory)
                            isGameApp(info) -> null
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

    private fun detectPackage(pkg: PackageInfo, info: ApplicationInfo, isSystem: Boolean): ScanResult {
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

        if (reasons.isNotEmpty()) return ScanResult(true, reasons.distinct())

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
        for (path in paths) {
            if (path.isBlank()) continue
            val file = File(path)
            if (!file.isFile || !file.canRead()) continue
            if (file.name.endsWith(".dex", ignoreCase = true)) {
                runCatching {
                    BufferedInputStream(FileInputStream(file)).use { scanStream(it, state, system) }
                }
            } else {
                scanZipDex(file, state, system)
            }
            if (state.shizuku && (!system || state.thirdPartySdk)) break
        }
        return DexResult(state.shizuku, state.thirdPartySdk)
    }

    private fun scanZipDex(file: File, state: DexState, needThirdParty: Boolean) {
        runCatching {
            ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.orEmpty()
                    if (!name.startsWith("classes") || !name.endsWith(".dex", ignoreCase = true)) continue
                    scanStream(zip, state, needThirdParty)
                    if (state.shizuku && (!needThirdParty || state.thirdPartySdk)) break
                }
            }
        }.onFailure { Log.v(TAG, "Unable to scan dex in ${file.name}: ${it.message}") }
    }

    private fun scanStream(input: InputStream, state: DexState, needThirdParty: Boolean) {
        val buffer = ByteArray(64 * 1024)
        var tail = ByteArray(0)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            val window = if (tail.isEmpty()) buffer.copyOf(read) else ByteArray(tail.size + read).also {
                tail.copyInto(it, 0)
                buffer.copyInto(it, tail.size, 0, read)
            }
            if (!state.shizuku && containsAny(window, SHIZUKU_DEX_MARKERS)) state.shizuku = true
            if (needThirdParty && !state.thirdPartySdk && containsAny(window, THIRD_PARTY_MARKERS)) {
                state.thirdPartySdk = true
            }
            if (state.shizuku && (!needThirdParty || state.thirdPartySdk)) return
            val keep = minOf(window.size, MAX_MARKER_SIZE - 1)
            tail = window.copyOfRange(window.size - keep, window.size)
        }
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