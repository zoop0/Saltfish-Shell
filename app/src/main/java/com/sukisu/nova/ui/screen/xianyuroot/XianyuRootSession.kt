package com.sukisu.nova.ui.screen.xianyuroot

import android.content.Context
import android.os.Build
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

enum class KernelSeries(val label: String, val major: Int) {
    FOUR("四系", 4),
    FIVE("五系", 5),
    SIX("六系", 6),
    UNKNOWN("未知", 0),
}

data class DeviceFingerprint(
    val kernelRelease: String,
    val kernelBase: String,
    val kernelSeries: KernelSeries,
    val model: String,
    val manufacturer: String,
    val deviceAliases: List<String>,
    val androidRelease: String,
    val androidApi: Int,
    val arch: String,
    val soc: String,
) {
    val displayName: String
        get() = listOf(manufacturer, model).filter { it.isNotBlank() }.joinToString(" ").trim().ifBlank { "未知机型" }
}

data class KsuMatch(
    val entry: KsuDeviceEntry,
    val modelScore: Int,
    val kernelExact: Boolean,
    val deviceFingerprint: String,
    val viaSoc: Boolean = false,
) {
    val matchHint: String
        get() = when {
            viaSoc -> "同内核同平台适配（${entry.soc.ifBlank { "SoC" }}）"
            kernelExact -> "内核构建指纹 + 机型精确匹配"
            else -> "内核基础版本 + 机型匹配"
        }
}

data class KsuBlockedMatch(
    val entry: KsuDeviceEntry,
    val reason: String,
)

data class KsuScanResult(
    val device: DeviceFingerprint,
    val matches: List<KsuMatch>,
    val blocked: List<KsuBlockedMatch>,
    val scannedTotal: Int = 0,
) {
    val hasMatches: Boolean get() = matches.isNotEmpty()
    val primary: KsuMatch? get() = matches.firstOrNull()
    val blockedHint: String? get() = blocked.firstOrNull()?.reason
}

data class KsuDeviceEntry(
    val id: String,
    val model: String,
    val canonicalModel: String,
    val name: String,
    val version: String,
    val androidVersion: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val filename: String = "ksu",
    val kernelRelease: String = "",
    val kernelSeries: String = "",
    val kernelMajor: Int = 0,
    val format: String = "shell",
    val androidMinApi: Int = 0,
    val androidMaxApi: Int = 0,
    val cve: String = "",
    val modelAliases: List<String> = emptyList(),
    val deviceCodes: List<String> = emptyList(),
    val deviceFingerprint: String = "",
    val fileFingerprint: String = "",
    val requiresLoader: Boolean = false,
    val loaderHint: String = "",
    val soc: String = "",
) {
    val isShell: Boolean get() = format.equals("shell", ignoreCase = true)
    val isProfile: Boolean get() = !isShell
    val seriesEnum: KernelSeries
        get() = when (kernelSeries.lowercase()) {
            "four" -> KernelSeries.FOUR
            "five" -> KernelSeries.FIVE
            "six" -> KernelSeries.SIX
            else -> when (kernelMajor) {
                4 -> KernelSeries.FOUR
                5 -> KernelSeries.FIVE
                6 -> KernelSeries.SIX
                else -> KernelSeries.UNKNOWN
            }
        }
    val formatLabel: String
        get() = when (format.lowercase()) {
            "shell" -> "自包含提权脚本"
            "profile_json" -> "JSON 内核配置"
            "profile_kv" -> "key=value 内核配置"
            "profile_bin" -> "二进制内核配置"
            else -> "KSU 配置"
        }
    val displaySubtitle: String
        get() = buildString {
            if (kernelRelease.isNotBlank()) append(kernelRelease)
            if (kernelSeries.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(seriesEnum.label)
            }
            if (isNotEmpty()) append(" · ")
            append(formatLabel)
            if (soc.isNotBlank()) append(" · $soc")
        }
}

data class KsuLoaderInfo(
    val name: String,
    val version: String,
    val versionCode: Int,
    val packageName: String,
    val activityName: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val note: String = "",
) {
    val isComplete: Boolean get() = packageName.isNotBlank() && downloadUrl.isNotBlank() && sha256.length == 64
}

data class KsuManagerInfo(
    val name: String,
    val version: String,
    val versionCode: Int,
    val packageName: String,
    val downloadUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val note: String = "",
) {
    val isComplete: Boolean get() = packageName.isNotBlank() && downloadUrl.isNotBlank() && sha256.length == 64
}

data class KsuCatalogResult(
    val entries: List<KsuDeviceEntry> = emptyList(),
    val loader: KsuLoaderInfo? = null,
    val manager: KsuManagerInfo? = null,
    val serverConnected: Boolean = false,
    val fromCache: Boolean = false,
    val error: String? = null,
)

object XianyuRootSession {
    @Volatile
    var pendingScript: String? = null

    private const val CACHE_FILE = "ksu-catalog-cache.json"
    private const val TIANA_MANIFEST_PATH = "/ksu-manifest/stable"
    private const val GITHUB_MANIFEST_URL =
        "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/ksu-devices.json"

    fun consumePendingScript(): String? {
        val script = pendingScript
        pendingScript = null
        return script
    }

    fun shellRunning(): Boolean = AdbSessionManager.isConnected()

    /** 自包含脚本写入 /storage/emulated/0/ksu；无权限时回退到应用外置目录。 */
    fun preferredKsuFile(context: Context): File {
        val public = File("/storage/emulated/0/ksu")
        val usable = runCatching {
            if (public.exists()) public.canWrite() else public.parentFile?.canWrite() == true
        }.getOrDefault(false)
        if (usable) return public
        val external = context.getExternalFilesDir(null) ?: context.filesDir
        return File(external, "ksu")
    }

    /** 五/六系 profile 不覆盖 /storage/emulated/0/ksu，统一放进 Oplus Root 导入目录。 */
    fun preferredProfileFile(context: Context, entry: KsuDeviceEntry): File {
        val name = entry.filename.ifBlank { "profile_${entry.id}.json" }
        val publicDir = File("/storage/emulated/0/Download/OplusRootKProfile")
        val usable = runCatching {
            publicDir.mkdirs()
            publicDir.isDirectory && publicDir.canWrite()
        }.getOrDefault(false)
        if (usable) return File(publicDir, name)
        val external = context.getExternalFilesDir(null) ?: context.filesDir
        return File(File(external, "OplusRootKProfile"), name)
    }

    fun isLoaderInstalled(loader: KsuLoaderInfo?): Boolean {
        val pkg = loader?.packageName?.takeIf { it.isNotBlank() } ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            ksuApp.packageManager.getPackageInfo(pkg, 0) != null
        }.getOrDefault(false)
    }

    fun isPackageInstalled(pkg: String?): Boolean {
        val name = pkg?.takeIf { it.isNotBlank() } ?: return false
        return runCatching {
            @Suppress("DEPRECATION")
            ksuApp.packageManager.getPackageInfo(name, 0) != null
        }.getOrDefault(false)
    }

    fun kernelCheckForTerminal(entry: KsuDeviceEntry, actualKernel: String): Pair<Boolean, String> {
        val actualNorm = normalizeKernelRelease(actualKernel)
        val expectedNorm = normalizeKernelRelease(entry.kernelRelease)
        if (actualNorm.isNotEmpty() && actualNorm == expectedNorm) {
            return true to "内核构建指纹校验通过：$actualKernel"
        }
        val actualBase = kernelBaseOf(actualKernel)
        val expectedBase = kernelBaseOf(entry.kernelRelease)
        if (entry.isShell && actualBase.isNotEmpty() && expectedBase.isNotEmpty() && actualBase == expectedBase) {
            return true to "内核基础版本校验通过（同基础版本）：$actualKernel"
        }
        return false to "内核指纹不匹配：设备 $actualKernel ≠ 配置 ${entry.kernelRelease}，已停止执行"
    }

    suspend fun fetchCatalog(context: Context): KsuCatalogResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val client = ksuApp.okhttpClient.newBuilder()
            .callTimeout(9_000, TimeUnit.MILLISECONDS)
            .connectTimeout(5_000, TimeUnit.MILLISECONDS)
            .readTimeout(7_000, TimeUnit.MILLISECONDS)
            .build()

        var lastError: String? = null

        // 1) 真实后台连接：Tiana Function `/ksu-manifest/stable` 由线上服务直接返回清单。
        val serverRaw = runCatching {
            client.newCall(TianaBackend.request(TIANA_MANIFEST_PATH).build()).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                response.body?.string().orEmpty()
            }
        }.getOrNull()
        val serverPayload = serverRaw?.let { parseManifest(it) }
        if (serverPayload != null && serverPayload.entries.isNotEmpty()) {
            saveCache(appContext, serverRaw)
            return@withContext KsuCatalogResult(
                entries = serverPayload.entries,
                loader = serverPayload.loader,
                manager = serverPayload.manager,
                serverConnected = true,
                fromCache = false,
            )
        } else if (serverRaw != null) {
            lastError = "服务器清单格式无效"
        } else {
            lastError = "服务器未连接"
        }

        // 2) 服务器不可达时使用开源仓库最新清单，保证离线/断网仍可正常查看。
        val githubRaw = runCatching {
            client.newCall(Request.Builder().url(GITHUB_MANIFEST_URL).build()).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                response.body?.string().orEmpty()
            }
        }.getOrNull()
        val githubPayload = githubRaw?.let { parseManifest(it) }
        if (githubPayload != null && githubPayload.entries.isNotEmpty()) {
            saveCache(appContext, githubRaw)
            return@withContext KsuCatalogResult(
                entries = githubPayload.entries,
                loader = githubPayload.loader,
                manager = githubPayload.manager,
                serverConnected = false,
                fromCache = false,
            )
        }

        // 3) 完全离线时回退到上次成功保存的清单。
        val cacheRaw = readCache(appContext)
        val cachePayload = cacheRaw?.let { parseManifest(it) }
        if (cachePayload != null && cachePayload.entries.isNotEmpty()) {
            return@withContext KsuCatalogResult(
                entries = cachePayload.entries,
                loader = cachePayload.loader,
                manager = cachePayload.manager,
                serverConnected = false,
                fromCache = true,
            )
        }

        KsuCatalogResult(
            serverConnected = false,
            fromCache = false,
            error = lastError ?: "无法获取 KSU 清单",
        )
    }

    private fun saveCache(context: Context, raw: String?) {
        if (raw.isNullOrBlank()) return
        runCatching {
            File(context.filesDir, CACHE_FILE).writeText(raw, Charsets.UTF_8)
        }
    }

    private fun readCache(context: Context): String? = runCatching {
        File(context.filesDir, CACHE_FILE).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    }.getOrNull()

    private data class ManifestPayload(
        val entries: List<KsuDeviceEntry>,
        val loader: KsuLoaderInfo?,
        val manager: KsuManagerInfo?,
    )

    private fun parseManifest(raw: String): ManifestPayload? {
        if (raw.isBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray("entries") ?: return null
            val entries = ArrayList<KsuDeviceEntry>()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val url = o.optString("downloadUrl").trim()
                val sha = o.optString("sha256").trim().lowercase()
                if (url.isEmpty() || sha.length != 64) continue
                entries += KsuDeviceEntry(
                    id = o.optString("id").ifBlank { "ksu-$i" },
                    model = o.optString("model").trim(),
                    canonicalModel = o.optString("canonicalModel").ifBlank { o.optString("model").trim() },
                    name = o.optString("name").ifBlank { o.optString("model").ifBlank { "KernelSU 临时 Root" } },
                    version = o.optString("version").ifBlank { "未知版本" },
                    androidVersion = o.optString("androidVersion").trim(),
                    downloadUrl = url,
                    sha256 = sha,
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    filename = o.optString("filename").ifBlank { "ksu" },
                    kernelRelease = o.optString("kernelRelease").trim(),
                    kernelSeries = o.optString("kernelSeries").trim(),
                    kernelMajor = o.optInt("kernelMajor", 0),
                    format = o.optString("format").ifBlank { "shell" }.trim(),
                    androidMinApi = o.optInt("androidMinApi", 0),
                    androidMaxApi = o.optInt("androidMaxApi", 0),
                    cve = o.optString("cve").trim(),
                    modelAliases = o.optJSONArray("modelAliases").stringList(),
                    deviceCodes = o.optJSONArray("deviceCodes").stringList(),
                    deviceFingerprint = o.optString("deviceFingerprint").trim().lowercase(),
                    fileFingerprint = o.optString("fileFingerprint").trim().lowercase(),
                    requiresLoader = o.optBoolean("requiresLoader", false),
                    loaderHint = o.optString("loaderHint").trim(),
                    soc = o.optString("soc").trim(),
                )
            }
            val loaderObj = root.optJSONObject("loader")
            val loader = loaderObj?.let {
                KsuLoaderInfo(
                    name = it.optString("name").ifBlank { "Oplus Root 加载器" },
                    version = it.optString("version").trim(),
                    versionCode = it.optInt("versionCode", 0),
                    packageName = it.optString("packageName").trim(),
                    activityName = it.optString("activityName").trim(),
                    downloadUrl = it.optString("downloadUrl").trim(),
                    sha256 = it.optString("sha256").trim().lowercase(),
                    sizeBytes = it.optLong("sizeBytes", 0L),
                    note = it.optString("note").trim(),
                ).takeIf { info -> info.downloadUrl.isNotBlank() && info.sha256.length == 64 }
            }
            val manager = root.optJSONObject("manager")?.let {
                KsuManagerInfo(
                    name = it.optString("name").ifBlank { "KernelSU 面具" },
                    version = it.optString("version").trim(),
                    versionCode = it.optInt("versionCode", 0),
                    packageName = it.optString("packageName").trim(),
                    downloadUrl = it.optString("downloadUrl").trim(),
                    sha256 = it.optString("sha256").trim().lowercase(),
                    sizeBytes = it.optLong("sizeBytes", 0L),
                    note = it.optString("note").trim(),
                ).takeIf { info -> info.downloadUrl.isNotBlank() && info.sha256.length == 64 }
            }
            ManifestPayload(entries, loader, manager)
        }.getOrNull()
    }

    private fun org.json.JSONArray?.stringList(): List<String> {
        if (this == null) return emptyList()
        val out = ArrayList<String>(length())
        for (i in 0 until length()) {
            val value = optString(i).trim()
            if (value.isNotEmpty()) out += value
        }
        return out
    }

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun normalizeModelToken(text: String): String =
        text.trim().lowercase().replace(Regex("[\\s_\\-+]+"), "")

    private fun normalizeSocToken(text: String): String =
        text.trim().lowercase().replace(Regex("[^a-z0-9]+"), "")

    fun normalizeKernelRelease(release: String): String =
        release.trim().lowercase().trimEnd('+')

    fun kernelBaseOf(release: String): String =
        Regex("^(\\d+\\.\\d+\\.\\d+)").find(release.trim())?.groupValues?.getOrNull(1) ?: ""

    fun kernelSeriesOf(release: String): KernelSeries {
        val major = Regex("^(\\d+)\\.").find(release.trim())?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        return when (major) {
            4 -> KernelSeries.FOUR
            5 -> KernelSeries.FIVE
            6 -> KernelSeries.SIX
            else -> KernelSeries.UNKNOWN
        }
    }

    fun readKernelRelease(): String {
        val prop = System.getProperty("os.version")?.trim().orEmpty()
        if (prop.isNotEmpty()) return prop
        return runCatching {
            val version = File("/proc/version").readText()
            Regex("Linux version\\s+(\\S+)").find(version)?.groupValues?.getOrNull(1)
        }.getOrNull().orEmpty()
    }

    private fun systemProperty(key: String): String = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val getter = clazz.getMethod("get", String::class.java, String::class.java)
        (getter.invoke(null, key, "") as? String).orEmpty()
    }.getOrDefault("")

    private fun readSocRaw(): String {
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
        val candidates = listOf(
            socModel,
            systemProperty("ro.soc.model"),
            systemProperty("ro.board.platform"),
            systemProperty("ro.hardware"),
            systemProperty("ro.product.board"),
        )
        return candidates.firstOrNull { it.isNotBlank() && it.lowercase() != "unknown" }.orEmpty().trim()
    }

    fun currentDevice(): DeviceFingerprint {
        val kernel = readKernelRelease()
        val aliases = listOf(
            "${Build.MANUFACTURER} ${Build.MODEL}",
            Build.MODEL,
            Build.DEVICE,
            Build.PRODUCT,
            "${Build.BRAND} ${Build.MODEL}",
        ).filter { it.isNotBlank() }
            .map { normalizeModelToken(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        return DeviceFingerprint(
            kernelRelease = kernel.ifBlank { "未知" },
            kernelBase = kernelBaseOf(kernel),
            kernelSeries = kernelSeriesOf(kernel),
            model = Build.MODEL.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            deviceAliases = aliases,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            androidApi = Build.VERSION.SDK_INT,
            arch = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            soc = readSocRaw(),
        )
    }

    private fun kernelMatches(entry: KsuDeviceEntry, device: DeviceFingerprint): Pair<Boolean, Boolean>? {
        if (entry.kernelRelease.isBlank()) return null
        val actualNorm = normalizeKernelRelease(device.kernelRelease)
        val expectedNorm = normalizeKernelRelease(entry.kernelRelease)
        if (actualNorm.isNotEmpty() && actualNorm == expectedNorm) return true to true
        // 自包含脚本头只写基础版本（如 4.19.191+），允许同基础版本 + 厂商 perf 后缀；
        // profile 必须完整 uname -r 精确一致（不同 build 指纹不同，指纹不对会出现有权限但不可用）。
        if (entry.isShell) {
            val actualBase = device.kernelBase
            val expectedBase = kernelBaseOf(entry.kernelRelease)
            if (actualBase.isNotEmpty() && expectedBase.isNotEmpty() && actualBase == expectedBase) {
                return true to false
            }
        }
        return false to false
    }

    private fun modelScore(entry: KsuDeviceEntry, device: DeviceFingerprint): Int {
        val candidates = device.deviceAliases
        val codes = entry.deviceCodes.map { normalizeModelToken(it) }.filter { it.isNotEmpty() }
        if (codes.any { it in candidates }) return 140

        val aliases = (entry.modelAliases + listOf(entry.model, entry.canonicalModel, entry.name))
            .map { normalizeModelToken(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (aliases.any { it in candidates }) return 110

        var partial = 0
        for (alias in aliases) {
            if (alias.length < 5) continue
            for (candidate in candidates) {
                if (candidate.length < 4) continue
                if (candidate.contains(alias) || alias.contains(candidate)) {
                    partial = maxOf(partial, 70)
                }
            }
        }
        return partial
    }

    private fun socMatches(entry: KsuDeviceEntry, device: DeviceFingerprint): Boolean {
        val expected = normalizeSocToken(entry.soc)
        val actual = normalizeSocToken(device.soc)
        if (expected.isEmpty() || actual.isEmpty()) return false
        return actual == expected || actual.contains(expected) || expected.contains(actual)
    }

    fun deviceFingerprintFor(entry: KsuDeviceEntry, actualKernel: String): String {
        val actualKey = if (entry.isShell) kernelBaseOf(actualKernel) else normalizeKernelRelease(actualKernel)
        val canonical = entry.canonicalModel.trim().lowercase()
        return sha256Hex("sfksu-device-v2|$actualKey|$canonical|${entry.format.trim().lowercase()}")
    }

    fun runtimeFingerprintFor(entry: KsuDeviceEntry, device: DeviceFingerprint): String =
        sha256Hex(
            "sfksu-runtime-v3|${normalizeKernelRelease(device.kernelRelease)}|" +
                "${normalizeModelToken(device.displayName)}|${normalizeSocToken(device.soc)}|" +
                "${device.androidApi}|${entry.sha256.lowercase()}"
        )

    fun fileFingerprintFor(entry: KsuDeviceEntry, actualFileSha256: String): String {
        val kernelKey = if (entry.isShell) kernelBaseOf(entry.kernelRelease) else normalizeKernelRelease(entry.kernelRelease)
        val canonical = entry.canonicalModel.trim().lowercase()
        return sha256Hex("sfksu-file-v2|${actualFileSha256.lowercase()}|$kernelKey|$canonical")
    }

    fun scanDevice(entries: List<KsuDeviceEntry>, device: DeviceFingerprint = currentDevice()): KsuScanResult {
        val matches = ArrayList<KsuMatch>()
        val blocked = ArrayList<KsuBlockedMatch>()
        for (entry in entries) {
            if (entry.kernelRelease.isBlank()) continue

            // 清单指纹自检：防止清单条目被替换后仍用旧指纹放行。
            if (entry.deviceFingerprint.isNotBlank()) {
                val manifestFp = deviceFingerprintFor(entry, entry.kernelRelease)
                if (!manifestFp.equals(entry.deviceFingerprint, ignoreCase = true)) {
                    blocked += KsuBlockedMatch(entry, "清单设备指纹校验失败：${entry.name} 的配置指纹已被修改")
                    continue
                }
            }

            val kernel = kernelMatches(entry, device)
                ?: continue
            val (kernelOk, kernelExact) = kernel
            val score = modelScore(entry, device)
            val viaSoc = score == 0 && entry.isShell && entry.seriesEnum == KernelSeries.FOUR &&
                socMatches(entry, device)

            if (!kernelOk) {
                if (score > 0) {
                    blocked += KsuBlockedMatch(
                        entry,
                        "内核指纹不一致：设备 ${device.kernelRelease} ≠ 配置 ${entry.kernelRelease}",
                    )
                }
                continue
            }
            if (score <= 0 && !viaSoc) continue

            if (entry.androidMinApi > 0 && entry.androidMaxApi > 0 &&
                (device.androidApi < entry.androidMinApi || device.androidApi > entry.androidMaxApi)
            ) {
                blocked += KsuBlockedMatch(
                    entry,
                    "Android 版本不匹配：设备 Android ${device.androidRelease}（API ${device.androidApi}）不在配置 ${entry.androidVersion} 支持范围",
                )
                continue
            }

            val runtimeFp = runtimeFingerprintFor(entry, device)
            matches += KsuMatch(
                entry = entry,
                modelScore = if (viaSoc) 60 else score,
                kernelExact = kernelExact,
                deviceFingerprint = runtimeFp,
                viaSoc = viaSoc,
            )
        }
        matches.sortWith(
            compareByDescending<KsuMatch> { it.modelScore }
                .thenByDescending { it.kernelExact }
                .thenBy { it.entry.seriesEnum.ordinal }
                .thenBy { it.entry.model.lowercase() },
        )
        return KsuScanResult(device, matches, blocked, entries.size)
    }

    fun buildTerminalScript(
        entry: KsuDeviceEntry,
        localPath: String,
        serverConnected: Boolean,
        shellReady: Boolean,
        loader: KsuLoaderInfo? = null,
    ): String {
        val available = serverConnected && shellReady
        val serverText = if (serverConnected) {
            if (available) "服务器已连接 · 当前可用" else "服务器已连接 · 当前不可用"
        } else "服务器未连接 · 当前不可用"
        val device = currentDevice()
        val escapedPath = localPath.replace("'", "'\\''")
        val expectedKernel = entry.kernelRelease.replace("'", "'\\''")
        val expectedBase = kernelBaseOf(entry.kernelRelease).replace("'", "'\\''")
        val expectedSha = entry.sha256.lowercase()
        val fp = runtimeFingerprintFor(entry, device)
        val loaderPkg = loader?.packageName.orEmpty().replace("'", "'\\''")
        val loaderActivity = loader?.activityName.orEmpty().replace("'", "'\\''")
        val profileName = entry.filename.ifBlank { "profile_${entry.id}.json" }.replace("'", "'\\''")
        val config = """
            S F S h e l l

            服务器状态: $serverText
            设备指纹:
              内核: ${device.kernelRelease} · ${device.kernelSeries.label}
              机型: ${device.displayName}
              平台: ${device.soc.ifBlank { "未知" }}
              安卓: ${device.androidRelease} (API ${device.androidApi})
              指纹: $fp
            KSU 配置文件:
              名称: ${entry.name}
              版本: ${entry.version}
              配置内核: $expectedKernel
              格式: ${entry.formatLabel}
              机型: ${Build.MANUFACTURER} ${Build.MODEL}
              平台: ${device.soc.ifBlank { "未知" }}
              系统: ${Build.DISPLAY}
              安卓: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
              文件: $localPath
              校验: $expectedSha
              匹配: ${if (entry.isShell) "四系/五系自包含脚本" else "Oplus Root 3.04 profile（需加载器）"}

            是否开始执行指令（y/n）
            y
            开始执行
        """.trimIndent()

        val kernelCheck = if (entry.isShell) {
            """
            if [ "${'$'}ACTUAL_K" = "$expectedKernel" ]; then
              echo "内核指纹校验通过：${'$'}ACTUAL_K"
            else
              case "${'$'}ACTUAL_K" in
                ${'$'}expectedBase*) echo "内核指纹校验通过（同基础版本）：${'$'}ACTUAL_K" ;;
                *) echo "内核指纹不匹配：${'$'}ACTUAL_K ≠ $expectedKernel，已停止执行"; exit 1 ;;
              esac
            fi
            """.trimIndent()
        } else {
            """
            if [ "${'$'}ACTUAL_K" != "$expectedKernel" ]; then
              echo "内核构建指纹不匹配：${'$'}ACTUAL_K ≠ $expectedKernel，已停止执行"
              echo "提示：内核版本不同即使已有临时权限也无法使用，请更新适配配置或全量包适配。"
              exit 1
            fi
            echo "内核构建指纹校验通过：${'$'}ACTUAL_K"
            """.trimIndent()
        }

        val executeBlock = if (entry.isShell) {
            """
            echo '--- 转移并执行 KSU ---'
            echo 'cp /storage/emulated/0/ksu /data/local/tmp/ksu && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu'
            if [ '$escapedPath' != '/storage/emulated/0/ksu' ]; then cp '$escapedPath' /data/local/tmp/ksu; else cp /storage/emulated/0/ksu /data/local/tmp/ksu; fi && chmod 755 /data/local/tmp/ksu && ls -l /data/local/tmp/ksu
            echo 'sh /data/local/tmp/ksu'
            sh /data/local/tmp/ksu
            echo '--- 权限与 KSU 模块校验 ---'
            if timeout 5 su -c id 2>/dev/null | grep -q 'uid=0'; then echo 'Root 权限校验通过：uid=0'; else echo 'Root 权限未通过：可能尚未提权成功，或内核指纹不匹配导致已有权限但无法使用'; fi
            if [ -d /sys/module/kernelsu ] || [ -d /sys/module/kernelsu_next ]; then echo 'KernelSU 模块已加载'; else echo '未检测到 KernelSU 内核模块'; fi
            """.trimIndent()
        } else {
            """
            echo '--- 转移 profile 到 Oplus Root 导入目录 ---'
            PROFILE_DIR=/storage/emulated/0/Download/OplusRootKProfile
            mkdir -p "${'$'}PROFILE_DIR"
            if [ '$escapedPath' != "${'$'}PROFILE_DIR/$profileName" ]; then cp '$escapedPath' "${'$'}PROFILE_DIR/$profileName"; fi
            chmod 644 "${'$'}PROFILE_DIR/$profileName" 2>/dev/null || true
            ls -l "${'$'}PROFILE_DIR/$profileName"
            echo '--- 加载器与 KSU 模块校验 ---'
            if pm list packages 2>/dev/null | grep -q '$loaderPkg'; then
              echo 'Oplus Root 3.04 加载器已安装'
              if [ -n '$loaderActivity' ]; then am start -n '$loaderPkg/$loaderActivity' >/dev/null 2>&1 || true; fi
              echo '已打开 Oplus Root：请选择 ${entry.name} 对应内核配置并点击一键提权，重启后失效。'
            else
              echo '未检测到 Oplus Root 3.04 加载器，请先在咸鱼临时 Root 页面安装加载器'
              exit 1
            fi
            echo '--- 权限与 KSU 模块校验 ---'
            if timeout 5 su -c id 2>/dev/null | grep -q 'uid=0'; then echo 'Root 权限校验通过：uid=0'; else echo 'Root 权限未通过：可能尚未提权成功，或内核指纹不匹配导致已有权限但无法使用'; fi
            if [ -d /sys/module/kernelsu ] || [ -d /sys/module/kernelsu_next ]; then echo 'KernelSU 模块已加载'; else echo '未检测到 KernelSU 内核模块'; fi
            """.trimIndent()
        }

        val script = buildString {
            appendLine("echo '${config.replace("'", "'\\''")}'")
            appendLine("echo '--- 检测终端权限 ---'")
            appendLine("id -u")
            appendLine("if [ \"\$(id -u)\" != '2000' ] && [ \"\$(id -u)\" != '0' ]; then echo '终端功能未获取 Shell 权限，请先激活无线调试'; exit 1; fi")
            appendLine("echo '终端功能完整，Shell 权限正常'")
            appendLine("echo '--- 设备内核指纹校验 ---'")
            appendLine("ACTUAL_K=\$(uname -r 2>/dev/null)")
            appendLine("if [ -z \"\$ACTUAL_K\" ]; then echo '无法读取内核版本，已停止执行'; exit 1; fi")
            appendLine("echo \"设备内核: \$ACTUAL_K | 配置内核: $expectedKernel\"")
            appendLine(kernelCheck)
            appendLine("echo '--- 校验 KSU 文件 ---'")
            appendLine("if [ -f '$escapedPath' ]; then ls -l '$escapedPath'; else echo '未找到 KSU 文件：$escapedPath'; exit 1; fi")
            appendLine("EXPECTED_SHA='$expectedSha'")
            appendLine("if command -v sha256sum >/dev/null 2>&1; then")
            appendLine("  ACTUAL_SHA=\$(sha256sum '$escapedPath' | awk '{print \$1}')")
            appendLine("  if [ \"\$ACTUAL_SHA\" != \"\$EXPECTED_SHA\" ]; then echo 'KSU 文件 SHA-256 指纹校验失败，已停止执行'; exit 1; fi")
            appendLine("  echo 'KSU 文件 SHA-256 校验通过'")
            appendLine("else")
            appendLine("  echo '系统缺少 sha256sum，已由 App 完成下载校验'")
            appendLine("fi")
            appendLine(executeBlock)
        }
        return if (shellReady) script else "echo '${config.replace("'", "'\\''")}'\necho '终端未获取 Shell 权限，请先激活无线调试'\nexit 1"
    }
}
