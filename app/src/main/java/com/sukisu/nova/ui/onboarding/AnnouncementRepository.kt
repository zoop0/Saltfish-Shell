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
import java.util.concurrent.TimeUnit

data class RemoteAnnouncement(
    val id: String,
    val title: String,
    val body: String,
)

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
        RemoteAnnouncement(id, title, body)
    }.getOrNull()

    /** Reads the published announcement from the project backend; null means disabled/offline. */
    suspend fun fetch(context: Context): RemoteAnnouncement? = withContext(Dispatchers.IO) {
        runCatching {
            val client = ksuApp.okhttpClient.newBuilder()
                .callTimeout(6, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder()
                .url(URL)
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                parse(response.body.string())
            }
        }.getOrNull()
    }
}