package com.sukisu.nova.data.model

import com.sukisu.nova.ui.util.module.LatestVersionInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Strict parser for the public update channel. Candidate metadata is intentionally
 * incompatible with this schema: only a manually published manifest is accepted.
 */
object AppUpdateManifestParser {
    private const val RELEASE_ASSET_PREFIX =
        "https://github.com/zoop0/Saltfish-Shell/releases/download/"

    fun parse(raw: String, expectedPackageName: String): LatestVersionInfo? = runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        require(root["schema"]?.jsonPrimitive?.contentOrNull == "1")
        require(root["status"]?.jsonPrimitive?.contentOrNull == "published")
        require(root["packageName"]?.jsonPrimitive?.contentOrNull == expectedPackageName)

        val versionCode = root["versionCode"]?.jsonPrimitive?.longOrNull
            ?: error("Missing versionCode")
        require(versionCode > 0L)
        val versionName = root["versionName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(versionName.isNotBlank())
        val changelog = root["changelog"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val title = root["title"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        // Older manifests remain optional-update releases by default.
        val forceUpdateElement = root["forceUpdate"]
        val forceUpdate = if (forceUpdateElement == null) false else {
            forceUpdateElement.jsonPrimitive.booleanOrNull
                ?: error("forceUpdate must be a JSON boolean")
        }
        val apk = root["apk"]?.jsonObject ?: error("Missing APK metadata")
        val url = apk["downloadUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val sha256 = apk["sha256"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(url.startsWith(RELEASE_ASSET_PREFIX))
        require(sha256.matches(Regex("[0-9a-fA-F]{64}")))

        LatestVersionInfo(
            versionCode = versionCode,
            downloadUrl = url,
            changelog = changelog,
            sha256 = sha256.lowercase(),
            versionName = versionName,
            forceUpdate = forceUpdate,
            title = title,
        )
    }.getOrNull()
}
