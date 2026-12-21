package com.sukisu.nova.ui.component

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.ksuApp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val APP_ANNOUNCEMENT_URL =
    "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-announcement.json"

private data class AppAnnouncement(
    val id: String,
    val title: String,
    val body: String,
)

private fun parseAnnouncement(raw: String): AppAnnouncement? = runCatching {
    val root = Json.parseToJsonElement(raw).jsonObject
    require(root["schema"]?.jsonPrimitive?.contentOrNull == "1")
    require(root["status"]?.jsonPrimitive?.contentOrNull == "published")
    val id = root["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val title = root["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
    val body = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
    require(id.isNotBlank() && title.isNotBlank() && body.isNotBlank())
    AppAnnouncement(id, title, body)
}.getOrNull()

@Composable
fun AppAnnouncementGate(
    enabled: Boolean,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember {
        context.getSharedPreferences("saltfish_announcements", Context.MODE_PRIVATE)
    }
    var announcement by remember { mutableStateOf<AppAnnouncement?>(null) }
    var finished by remember { mutableStateOf(false) }

    LaunchedEffect(enabled) {
        if (!enabled || finished) return@LaunchedEffect
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(APP_ANNOUNCEMENT_URL)
                    .header("Cache-Control", "no-cache")
                    .build()
                ksuApp.okhttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                    parseAnnouncement(response.body.string())
                }
            }
        }
        val current = result.getOrNull()
        val dismissedId = preferences.getString("dismissed_announcement_id", null)
        if (current != null && current.id != dismissedId) {
            announcement = current
        } else {
            finished = true
            onFinished()
        }
    }

    val current = announcement ?: return
    fun skipAnnouncement() {
        preferences.edit().putString("dismissed_announcement_id", current.id).apply()
        announcement = null
        finished = true
        onFinished()
    }

    AlertDialog(
        onDismissRequest = { skipAnnouncement() },
        title = { Text(current.title) },
        text = { Text(current.body) },
        confirmButton = {
            TextButton(onClick = { skipAnnouncement() }) {
                Text(stringResource(R.string.announcement_skip))
            }
        },
    )
}
