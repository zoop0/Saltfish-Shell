package com.sukisu.nova.ui.onboarding

import android.content.Context
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class RemoteAnnouncement(
    val id: String,
    val title: String,
    val body: String,
    val publishedAt: String = "",
) {
    /** Changes whenever the backend edits the announcement, even if the id stays the same. */
    fun signature(): String {
        val raw = "$id\u001f$title\u001f$body\u001f$publishedAt"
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
        )
    }.getOrNull()

    /** Reads the published announcement from the project backend; null means disabled/offline. */
    suspend fun fetch(context: Context): RemoteAnnouncement? = withContext(Dispatchers.IO) {
        runCatching {
            val client = ksuApp.okhttpClient.newBuilder()
                .callTimeout(6, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder()
                // Query timestamp avoids a stale raw.githubusercontent.com CDN
                // copy so a newly posted announcement is picked up immediately.
                .url("$URL?t=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                parse(response.body.string())
            }
        }.getOrNull()
    }
}

/** Remembers which announcement content was already shown, not just its id. */
object AnnouncementDismissStore {
    private const val PREFS = "saltfish_announcements"
    private const val KEY_ID = "dismissed_announcement_id"
    private const val KEY_SIGNATURE = "dismissed_announcement_signature"

    fun isDismissed(context: Context, announcement: RemoteAnnouncement): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedSignature = prefs.getString(KEY_SIGNATURE, null)
        if (!savedSignature.isNullOrBlank()) {
            return savedSignature == announcement.signature()
        }
        return prefs.getString(KEY_ID, null) == announcement.id
    }

    fun dismiss(context: Context, announcement: RemoteAnnouncement) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ID, announcement.id)
            .putString(KEY_SIGNATURE, announcement.signature())
            .apply()
    }
}
