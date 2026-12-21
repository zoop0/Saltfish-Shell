package com.sukisu.nova.ui.util

import android.net.Uri
import android.os.Build
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.data.registry.ExpectedFile
import com.sukisu.nova.data.model.AppUpdateManifestParser
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.util.module.LatestVersionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import okhttp3.Request

suspend fun download(
    url: String,
    fileName: String,
    onDownloaded: (Uri) -> Unit = {},
    onDownloading: () -> Unit = {},
    onProgress: (Int) -> Unit = {},
    expected: ExpectedFile? = null,
    onFailed: (DownloadManager.DownloadState) -> Unit = {},
) {
    onDownloading()
    val downloadId = DownloadManager.enqueue(
        context = ksuApp,
        url = url,
        fileName = fileName,
        onCompleted = onDownloaded,
        expected = expected,
    )
    val finalState = DownloadManager.downloads
        .onEach { map -> map[downloadId]?.let { onProgress(it.progress) } }
        .first { map ->
            val status = map[downloadId]?.status
            status == DownloadManager.Status.COMPLETED || status == DownloadManager.Status.FAILED
        }[downloadId]
    if (finalState?.status == DownloadManager.Status.FAILED) {
        withContext(Dispatchers.Main) { onFailed(finalState) }
    }
}

internal suspend fun isDownloadAvailable(uri: Uri): Boolean = withContext(Dispatchers.IO) {
    runCatching { ksuApp.contentResolver.openFileDescriptor(uri, "r").use { it != null } }
        .getOrDefault(false)
}

/**
 * Production manager updates come only from this repository's explicitly published manifest.
 * Drafts, prereleases and CI artifacts are never queried by the production update checker.
 */
fun checkNewVersion(): LatestVersionInfo {
    if (!isNetworkAvailable(ksuApp)) return LatestVersionInfo()
    return runCatching {
        ksuApp.okhttpClient.newCall(
            Request.Builder().url(APP_UPDATE_MANIFEST_URL).build(),
        ).execute().use { response ->
            if (!response.isSuccessful) {
                android.util.Log.w("UpdateCheck", "Saltfish manifest: HTTP ${response.code}")
                return LatestVersionInfo()
            }
            val body = response.body
            if (body.contentLength() > MAX_UPDATE_MANIFEST_BYTES) return LatestVersionInfo()
            AppUpdateManifestParser.parse(body.string(), BuildConfig.APPLICATION_ID)
                ?: LatestVersionInfo()
        }
    }.onFailure {
        android.util.Log.w("UpdateCheck", "Saltfish update manifest could not be read", it)
    }.getOrDefault(LatestVersionInfo())
}

/** Optional development-channel check remains separate from the public production channel. */
fun checkNewCiVersion(): LatestVersionInfo {
    if (!isNetworkAvailable(ksuApp)) return LatestVersionInfo()
    val url = "$CI_RELEASE_API/tags/manager-ci"
    return runCatching {
        ksuApp.okhttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return LatestVersionInfo()
            val json = org.json.JSONObject(response.body.string())
            val assets = json.getJSONArray("assets")
            val versionCode = Regex("""\\((\\d+)\\)""").find(json.optString("name"))
                ?.groupValues?.get(1)?.toLongOrNull() ?: return LatestVersionInfo()
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: return LatestVersionInfo()
            val pattern = Regex("""^SukiSU_Nova_.+_${versionCode}-${Regex.escape(abi)}-release\\.apk$""")
            val apk = (0 until assets.length()).asSequence()
                .mapNotNull { assets.optJSONObject(it) }
                .firstOrNull { pattern.matches(it.optString("name")) }
                ?: return LatestVersionInfo()
            val downloadUrl = apk.optString("browser_download_url")
                .takeIf { it.startsWith(CI_RELEASE_ASSET_PREFIX) }
                ?: return LatestVersionInfo()
            LatestVersionInfo(versionCode, downloadUrl, json.optString("body"))
        }
    }.onFailure {
        android.util.Log.w("UpdateCheck", "CI update check failed", it)
    }.getOrDefault(LatestVersionInfo())
}

private const val APP_UPDATE_MANIFEST_URL =
    "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-update.json"
private const val CI_RELEASE_API =
    "https://git.zako.shirkneko.top:20004/api/v1/repos/shirkneko/SukiSU/releases"
private const val CI_RELEASE_ASSET_PREFIX =
    "https://git.zako.shirkneko.top:20004/shirkneko/SukiSU/releases/download/manager-ci/"
private const val MAX_UPDATE_MANIFEST_BYTES = 256L * 1024L
