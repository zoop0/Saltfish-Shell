package com.sukisu.nova.adbplugin

import com.sukisu.nova.data.model.AppUpdateUrls
import com.sukisu.nova.data.repository.RemoteManifestClient
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Metadata of the independently published ADB service plugin. */
data class RemotePluginInfo(
    val versionCode: Long,
    val versionName: String,
    val url: String,
    val sha256: String,
    val sizeBytes: Long,
    val changelog: String = "",
    val title: String = "",
    val minAppVersionCode: Long = 0L,
    val apiVersion: Int = AdbPluginManager.API_VERSION,
)

/**
 * Plugin updates are published separately from the main app manifest. A new
 * plugin can therefore be discovered and installed without shipping a new
 * main app build; only an incompatible plugin can ask the user to update the
 * main app first.
 */
object PluginUpdateChecker {
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/plugin-update.json"
    private const val MANIFEST_PATH = "docs/plugin-update.json"

    suspend fun check(): Result<RemotePluginInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            var backendRaw: String? = null
            for (attempt in 0 until 2) {
                backendRaw = runCatching {
                    ksuApp.okhttpClient.newCall(
                        TianaBackend.request("/plugin-manifest/stable").build()
                    ).execute().use { response ->
                        if (!response.isSuccessful) null else response.body.string()
                    }
                }.getOrNull()?.takeIf { it.isNotBlank() }
                if (backendRaw != null) break
                if (attempt == 0) Thread.sleep(200)
            }
            val raw = backendRaw ?: RemoteManifestClient.fetchText(
                ksuApp.okhttpClient,
                MANIFEST_PATH,
                MANIFEST_URL,
            )
            parse(raw)
        }
    }

    internal fun parse(raw: String): RemotePluginInfo? = runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        val status = root["status"]?.jsonPrimitive?.contentOrNull
        if (status != null && status != "published") return@runCatching null
        val pkg = root["packageName"]?.jsonPrimitive?.contentOrNull
        if (pkg != null && pkg != AdbPluginManager.PLUGIN_PACKAGE) error("package mismatch")
        val versionCode = root["versionCode"]?.jsonPrimitive?.longOrNull ?: error("versionCode")
        require(versionCode > 0L)
        val versionName = root["versionName"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        require(versionName.isNotEmpty())
        val apk = root["apk"]?.jsonObject
        val url = (root["url"]?.jsonPrimitive?.contentOrNull
            ?: apk?.get("downloadUrl")?.jsonPrimitive?.contentOrNull).orEmpty().trim()
        require(AppUpdateUrls.isAllowed(url))
        val sha = (root["sha256"]?.jsonPrimitive?.contentOrNull
            ?: apk?.get("sha256")?.jsonPrimitive?.contentOrNull).orEmpty().trim().lowercase()
        require(sha.matches(Regex("[0-9a-f]{64}")))
        val size = root["sizeBytes"]?.jsonPrimitive?.longOrNull
            ?: apk?.get("sizeBytes")?.jsonPrimitive?.longOrNull
            ?: 0L
        require(size > 0L)
        RemotePluginInfo(
            versionCode = versionCode,
            versionName = versionName,
            url = url,
            sha256 = sha,
            sizeBytes = size,
            changelog = root["changelog"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            title = root["title"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            minAppVersionCode = root["minAppVersionCode"]?.jsonPrimitive?.longOrNull ?: 0L,
            apiVersion = root["apiVersion"]?.jsonPrimitive?.intOrNull ?: AdbPluginManager.API_VERSION,
        )
    }.getOrNull()
}