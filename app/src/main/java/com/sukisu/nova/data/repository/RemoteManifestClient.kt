package com.sukisu.nova.data.repository

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64

/**
 * Reads the small JSON files published by the admin backend.
 *
 * raw.githubusercontent.com sits behind a CDN that can keep serving the old
 * copy for several minutes, which makes a freshly posted announcement or
 * update look missing. The GitHub Contents API is not CDN-cached, so try it
 * first and fall back to the raw URL (e.g. when the anonymous API quota is
 * exhausted) rather than leaving the app without data.
 */
object RemoteManifestClient {
    private const val API_CONTENTS =
        "https://api.github.com/repos/zoop0/Saltfish-Shell/contents/"

    fun fetchText(client: OkHttpClient, path: String, rawUrl: String): String {
        val apiResult = runCatching {
            val request = Request.Builder()
                .url("$API_CONTENTS$path?ref=master&t=${System.currentTimeMillis()}")
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val root = Json.parseToJsonElement(response.body.string()).jsonObject
                val encoded = root["content"]?.jsonPrimitive?.contentOrNull
                    ?: error("Missing content")
                String(Base64.getMimeDecoder().decode(encoded), Charsets.UTF_8)
            }
        }
        apiResult.getOrNull()?.let { return it }

        val rawRequest = Request.Builder()
            .url("$rawUrl?t=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(rawRequest).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body.string()
        }
    }
}
