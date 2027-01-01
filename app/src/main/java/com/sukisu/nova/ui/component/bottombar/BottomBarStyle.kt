package com.sukisu.nova.ui.component.bottombar

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.sukisu.nova.data.repository.RemoteManifestClient
import com.sukisu.nova.data.repository.TianaBackend
import com.sukisu.nova.ksuApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit

/**
 * Server-driven bottom dock style. The Spring Festival release replaces the
 * four dock icons with 3D “新 年 快 乐” glyphs (home / permission / terminal /
 * settings) while keeping the original frosted-glass dock untouched. The admin
 * backend can switch back to the stock icons or upload an optional dock
 * background at runtime. `text` / `showText` are kept only for manifest
 * backwards compatibility.
 */
data class BottomBarStyle(
    val enabled: Boolean = true,
    val showText: Boolean = true,
    val text: String = "新年快乐！",
    val textColor: Color = Color(0xFFFFD60A),
    val textColorHex: String = "#FFD60A",
    val imageUrl: String = "",
    val showTabs: Boolean = true,
) {
    val isActive: Boolean get() = enabled
    val hasImage: Boolean get() = imageUrl.startsWith("https://")
}

object BottomBarStyleRepository {
    private const val PREFS = "saltfish_bottom_bar"
    private const val KEY_CONFIG = "cached_config"
    private const val GITHUB_URL =
        "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-announcement.json"

    val Default = BottomBarStyle()

    private fun parseHexColor(raw: String?, fallback: Color): Pair<Color, String> {
        val value = raw?.trim().orEmpty()
        val hex = value.removePrefix("#")
        val normalized = when (hex.length) {
            6 -> "FF$hex"
            8 -> hex
            else -> return fallback to "#FFD60A"
        }
        val parsed = normalized.toLongOrNull(16) ?: return fallback to "#FFD60A"
        return Color(parsed) to "#${normalized.takeLast(6).uppercase()}"
    }

    /** Parses the optional bottomBar object from an announcement payload. */
    fun parse(raw: String): BottomBarStyle? = runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        val obj = root["bottomBar"]?.jsonObject ?: return@runCatching null
        val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
        val showText = obj["showText"]?.jsonPrimitive?.booleanOrNull ?: true
        val showTabs = obj["showTabs"]?.jsonPrimitive?.booleanOrNull ?: true
        val text = obj["text"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "新年快乐！" }
        val (color, hex) = parseHexColor(
            obj["textColor"]?.jsonPrimitive?.contentOrNull,
            Color(0xFFFFD60A),
        )
        val imageUrl = obj["imageUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        BottomBarStyle(
            enabled = enabled,
            showText = showText,
            text = text,
            textColor = color,
            textColorHex = hex,
            imageUrl = imageUrl.takeIf { it.startsWith("https://") }.orEmpty(),
            showTabs = showTabs,
        )
    }.getOrNull()

    private fun fromTiana(): BottomBarStyle? = runCatching {
        val client = ksuApp.okhttpClient.newBuilder()
            .callTimeout(1800, TimeUnit.MILLISECONDS)
            .build()
        client.newCall(TianaBackend.request("/announcement").get().build()).execute().use { response ->
            if (!response.isSuccessful) return@use null
            parse(response.body.string())
        }
    }.getOrNull()

    private fun fromGithub(): BottomBarStyle? = runCatching {
        val client = ksuApp.okhttpClient.newBuilder()
            .callTimeout(1800, TimeUnit.MILLISECONDS)
            .build()
        parse(RemoteManifestClient.fetchText(client, "docs/app-announcement.json", GITHUB_URL))
    }.getOrNull()

    suspend fun fetch(): BottomBarStyle? = withContext(Dispatchers.IO) {
        fromTiana() ?: fromGithub()
    }

    fun cached(context: Context): BottomBarStyle {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CONFIG, null)
        return raw?.let(::parse) ?: Default
    }

    fun cache(context: Context, style: BottomBarStyle) {
        val raw = """
            {"bottomBar":{"enabled":${style.enabled},"showText":${style.showText},"text":${jsonString(style.text)},"textColor":"${style.textColorHex}","imageUrl":${jsonString(style.imageUrl)},"showTabs":${style.showTabs}}}
        """.trimIndent()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_CONFIG, raw).apply()
    }

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}

@Composable
fun rememberBottomBarStyle(): BottomBarStyle {
    val context = LocalContext.current.applicationContext
    var style by remember { mutableStateOf(BottomBarStyleRepository.cached(context)) }
    LaunchedEffect(Unit) {
        while (isActive) {
            BottomBarStyleRepository.fetch()?.let { remote ->
                if (remote != style) {
                    style = remote
                    BottomBarStyleRepository.cache(context, remote)
                }
            }
            delay(10_000L)
        }
    }
    return style
}
