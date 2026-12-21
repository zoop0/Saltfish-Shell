package com.sukisu.nova.data.repository

import android.content.Context
import android.os.Build
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class SaltfishAppUpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val downloadUrl: String,
    val sha256: String,
    val changelog: String,
    val publishedAt: String,
)

@Serializable
private data class SaltfishAppUpdateManifest(
    val schemaVersion: Int,
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val downloadUrl: String,
    val sha256: String,
    val changelog: String = "",
    val publishedAt: String = "",
)

/**
 * Reads only the manually published production manifest. Drafts, CI artifacts,
 * and prereleases are never consulted by the installed app.
 */
class SaltfishAppUpdateRepository(
    context: Context,
    private val client: OkHttpClient = ksuApp.okhttpClient,
) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    suspend fun checkLatest(force: Boolean = false): SaltfishAppUpdateInfo? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val lastCheck = preferences.getLong(KEY_LAST_CHECK, 0L)
        if (!force && now - lastCheck in 0 until CHECK_INTERVAL_MS) {
            val cached = preferences.getString(KEY_MANIFEST, null)
            return@withContext cached?.takeIf(String::isNotBlank)?.let(::decodeUpdate)
        }

        val request = Request.Builder()
            .url(MANIFEST_URL)
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) {
                preferences.edit()
                    .putLong(KEY_LAST_CHECK, now)
                    .putString(KEY_MANIFEST, "")
                    .apply()
                return@withContext null
            }
            if (!response.isSuccessful) throw IOException("Update manifest request failed: HTTP ${response.code}")
            val raw = response.body.string()
            if (raw.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES) {
                throw IOException("Update manifest is too large")
            }
            val update = decodeUpdate(raw)
            preferences.edit()
                .putLong(KEY_LAST_CHECK, now)
                .putString(KEY_MANIFEST, raw)
                .apply()
            update
        }
    }

    private fun decodeUpdate(raw: String): SaltfishAppUpdateInfo? {
        val manifest = runCatching { JSON.decodeFromString(SaltfishAppUpdateManifest.serializer(), raw) }
            .getOrElse { throw IOException("Update manifest is invalid", it) }
        require(manifest.schemaVersion == 1) { "Unsupported update manifest version" }
        require(manifest.packageName == BuildConfig.APPLICATION_ID) { "Update package name does not match this app" }
        require(manifest.versionCode > 0L && manifest.versionName.isNotBlank()) { "Update version is invalid" }
        require(SHA256_PATTERN.matches(manifest.sha256)) { "Update checksum is invalid" }
        val url = manifest.downloadUrl.toHttpUrlOrNull()
            ?: throw IOException("Update download URL is invalid")
        require(url.isHttps && url.host == "github.com" && url.encodedPath.startsWith(RELEASE_PATH_PREFIX)) {
            "Update download URL is not an official Saltfish Shell release asset"
        }
        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) {
            "Update download URL contains unsupported components"
        }
        val currentVersion = installedVersionCode()
        if (manifest.versionCode <= currentVersion) return null
        return SaltfishAppUpdateInfo(
            versionCode = manifest.versionCode,
            versionName = manifest.versionName.take(64),
            downloadUrl = url.toString(),
            sha256 = manifest.sha256.lowercase(),
            changelog = manifest.changelog.take(MAX_CHANGELOG_CHARS),
            publishedAt = manifest.publishedAt.take(64),
        )
    }

    private fun installedVersionCode(): Long {
        val packageInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
    }

    companion object {
        const val MANIFEST_URL =
            "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-update.json"
        private const val PREFERENCES = "saltfish_app_update"
        private const val KEY_LAST_CHECK = "last_check_at"
        private const val KEY_MANIFEST = "last_manifest"
        private val CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(6)
        private const val MAX_MANIFEST_BYTES = 256 * 1024
        private const val MAX_CHANGELOG_CHARS = 12_000
        private const val RELEASE_PATH_PREFIX = "/zoop0/Saltfish-Shell/releases/download/"
        private val SHA256_PATTERN = Regex("^[0-9a-fA-F]{64}$")
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
