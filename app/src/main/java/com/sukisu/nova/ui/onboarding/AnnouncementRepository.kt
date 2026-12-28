package com.sukisu.nova.ui.onboarding

import android.content.Context
import com.sukisu.nova.data.repository.RemoteManifestClient
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class RemoteAnnouncement(
    val id: String,
    val title: String,
    val body: String,
    val publishedAt: String = "",
    val updatedAt: String = "",
) {
    /** Changes whenever the backend edits the announcement, even if the id stays the same. */
    fun signature(): String {
        val raw = "$id\u001f$title\u001f$body\u001f$publishedAt\u001f$updatedAt"
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

object AnnouncementRepository {
    private const val URL =
        "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-announcement.json"

    fun parse(raw: String): RemoteAnnouncement? = runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        require(root["schema"]?.jsonPrimitive?.contentOrNull == "1")
        require(root["status"]?.jsonPrimitive?.contentOrNull == "published")
        val id = root["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val title = root["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val body = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        require(id.isNotBlank() && title.isNotBlank() && body.isNotBlank())
        RemoteAnnouncement(
            id = id,
            title = title,
            body = body,
            publishedAt = root["publishedAt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            updatedAt = root["updatedAt"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        )
    }.getOrNull()

    /** Admin panel writes announcements to the Tiana backend, so prefer that over the cached GitHub copy. */
    private fun fetchFromBackend(): RemoteAnnouncement? = runCatching {
        val request = TianaBackend.request("/announcement").get().build()
        val client = ksuApp.okhttpClient.newBuilder()
            .callTimeout(2200, TimeUnit.MILLISECONDS)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            parse(response.body.string())
        }
    }.getOrNull()

    private fun fetchFromGithub(): RemoteAnnouncement? = runCatching {
        val client = ksuApp.okhttpClient.newBuilder()
            .callTimeout(2200, TimeUnit.MILLISECONDS)
            .build()
        val raw = RemoteManifestClient.fetchText(client, "docs/app-announcement.json", URL)
        parse(raw)
    }.getOrNull()

    /** Reads the published announcement from the project backend; null means disabled/offline. */
    suspend fun fetch(context: Context): RemoteAnnouncement? = withContext(Dispatchers.IO) {
        fetchFromBackend() ?: fetchFromGithub()
    }
}

/**
 * "24 小时内不再弹出公告" suppression.
 *
 * A normal confirm is intentionally NOT persisted: after the user swipes the app
 * out of recents and opens it again, the latest announcement is shown again.
 * Only the explicit 24-hour checkbox suppresses the same announcement, and it
 * automatically expires after 24 hours or as soon as the announcement changes.
 */
object AnnouncementDismissStore {
    private const val PREFS = "saltfish_announcements"
    private const val KEY_SIGNATURE = "suppressed_announcement_signature"
    private const val KEY_SUPPRESS_UNTIL = "suppressed_announcement_until"
    const val SUPPRESS_DURATION_MS = 24L * 60L * 60L * 1000L

    @Volatile
    private var sessionSeenSignature: String? = null

    /** In-memory only: avoids showing the same announcement twice during first-run onboarding. */
    fun markSessionSeen(announcement: RemoteAnnouncement) {
        sessionSeenSignature = announcement.signature()
    }

    fun consumeSessionSeen(announcement: RemoteAnnouncement): Boolean {
        if (sessionSeenSignature == announcement.signature()) {
            sessionSeenSignature = null
            return true
        }
        return false
    }

    fun isSuppressed(context: Context, announcement: RemoteAnnouncement): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_SIGNATURE, null) != announcement.signature()) return false
        val until = prefs.getLong(KEY_SUPPRESS_UNTIL, 0L)
        return until > System.currentTimeMillis()
    }

    fun suppress24h(context: Context, announcement: RemoteAnnouncement) {
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SIGNATURE, announcement.signature())
            .putLong(KEY_SUPPRESS_UNTIL, now + SUPPRESS_DURATION_MS)
            .apply()
    }
}
