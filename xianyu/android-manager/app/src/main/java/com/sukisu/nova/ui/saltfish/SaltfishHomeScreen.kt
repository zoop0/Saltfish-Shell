package com.sukisu.nova.ui.saltfish

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.net.HttpURLConnection
import java.net.URL

/**
 * Saltfish Shell home: immutable layout skeleton + remotely supplied theme tokens.
 *
 * Expected API response:
 * {
 *   "activeThemeId": "default",
 *   "themes": [{
 *     "id":"default", "name":"Default",
 *     "primaryColor":"#2878D0", "cardBg":"#FFFFFF",
 *     "bannerImage":"https://...", "textColor":"#202124",
 *     "backgroundColor":"#F7F8FA", "mutedTextColor":"#777777",
 *     "cornerRadius":18, "cardElevation":3
 *   }]
 * }
 *
 * The endpoint is supplied by the caller/configuration. No theme or image URL is
 * hard-coded here; an unavailable API always falls back to the neutral default.
 */
data class SaltfishTheme(
    val id: String = "builtin-default",
    val name: String = "Default",
    val primaryColor: Color = Color(0xFF2878D0),
    val cardBg: Color = Color.White,
    val bannerImage: String? = null,
    val textColor: Color = Color(0xFF202124),
    val backgroundColor: Color = Color(0xFFF7F8FA),
    val mutedTextColor: Color = Color(0xFF777777),
    val cornerRadius: Int = 18,
    val cardElevation: Int = 3
) {
    companion object {
        fun fromJson(value: JsonObject): SaltfishTheme = SaltfishTheme(
            id = value["id"]?.jsonPrimitive?.contentOrNull ?: "remote",
            name = value["name"]?.jsonPrimitive?.contentOrNull ?: "Theme",
            primaryColor = value.color("primaryColor", Color(0xFF2878D0)),
            cardBg = value.color("cardBg", Color.White),
            bannerImage = value["bannerImage"]?.jsonPrimitive?.contentOrNull,
            textColor = value.color("textColor", Color(0xFF202124)),
            backgroundColor = value.color("backgroundColor", Color(0xFFF7F8FA)),
            mutedTextColor = value.color("mutedTextColor", Color(0xFF777777)),
            cornerRadius = value["cornerRadius"]?.jsonPrimitive?.intOrNull?.coerceIn(8, 32) ?: 18,
            cardElevation = value["cardElevation"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 12) ?: 3
        )

        private fun JsonObject.color(key: String, fallback: Color): Color {
            val raw = this[key]?.jsonPrimitive?.contentOrNull ?: return fallback
            return runCatching {
                val hex = raw.removePrefix("#")
                val argb = when (hex.length) {
                    6 -> (0xFF000000L or hex.toLong(16)).toInt()
                    8 -> hex.toLong(16).toInt()
                    else -> return fallback
                }
                Color(argb)
            }.getOrDefault(fallback)
        }
    }
}

data class SaltfishThemeCatalog(
    val themes: List<SaltfishTheme>,
    val activeThemeId: String?
) {
    val active: SaltfishTheme
        get() = themes.firstOrNull { it.id == activeThemeId } ?: themes.firstOrNull()
            ?: SaltfishTheme()
}

/** Fetches the theme catalog off the main thread. Returns null on any API failure. */
object SaltfishThemeApi {
    suspend fun fetch(endpoint: String): SaltfishThemeCatalog? = withContext(Dispatchers.IO) {
        if (endpoint.isBlank()) return@withContext null
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/json")
                connect()
            }
            if (connection.responseCode !in 200..299) return@withContext null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val root = Json.parseToJsonElement(body).jsonObject
            val entries = root["themes"]?.jsonArray?.mapNotNull {
                (it as? JsonObject)?.let(SaltfishTheme::fromJson)
            }.orEmpty()
            if (entries.isEmpty()) {
                val single = runCatching { SaltfishTheme.fromJson(root) }.getOrNull()
                if (single == null) null else SaltfishThemeCatalog(listOf(single), single.id)
            } else {
                SaltfishThemeCatalog(
                    entries,
                    root["activeThemeId"]?.jsonPrimitive?.contentOrNull
                )
            }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}

@Composable
fun SaltfishHomeScreen(
    themeApiEndpoint: String,
    managerVersion: String,
    deviceModel: String,
    androidVersion: String,
    authorizedAppCount: Int,
    runningDuration: String,
    isServiceRunning: Boolean,
    onServiceToggle: (Boolean) -> Unit,
    onOpenThemeStore: () -> Unit,
    accountDisplayName: String? = null,
    accountAvatarUrl: String? = null,
    isAccountLoggedIn: Boolean = false,
    onAccountClick: () -> Unit,
    onThemeSelected: (String) -> Unit,
    onBottomAction: () -> Unit,
    onTabSelected: (HomeTab) -> Unit,
    selectedTab: HomeTab = HomeTab.HOME,
    modifier: Modifier = Modifier
) {
    var catalog by remember { mutableStateOf<SaltfishThemeCatalog?>(null) }
    var selectedThemeId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(themeApiEndpoint) {
        catalog = SaltfishThemeApi.fetch(themeApiEndpoint)
        selectedThemeId = catalog?.activeThemeId
    }

    val theme = catalog?.themes?.firstOrNull { it.id == selectedThemeId }
        ?: catalog?.active
        ?: SaltfishTheme()

    // The frame hierarchy below is intentionally fixed. Theme values only affect
    // colors, imagery, radii and elevation; they never add/remove/reorder sections.
    CompositionLocalProvider(LocalContentColor provides theme.textColor) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = theme.backgroundColor,
            bottomBar = {
                SaltfishTabBar(
                    selected = selectedTab,
                    theme = theme,
                    onSelected = onTabSelected
                )
            }
        ) { insets ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(insets),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Row(
                        Modifier.fillMaxWidth().height(48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Saltfish Shell", fontSize = 21.sp, fontWeight = FontWeight.Bold, color = theme.textColor)
                            Text("Beta", fontSize = 11.sp, color = theme.mutedTextColor)
                        }
                        Text("⌂", Modifier.clickable(onClick = onOpenThemeStore).padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 27.sp, color = theme.textColor)
                        Column(
                            Modifier.clickable(onClick = onAccountClick).padding(start = 4.dp, end = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            SaltfishAccountAvatar(
                                imageUrl = accountAvatarUrl,
                                loggedIn = isAccountLoggedIn,
                                theme = theme
                            )
                        }
                    }
                }
                item {
                    SaltfishBanner(
                        running = isServiceRunning,
                        theme = theme,
                        onToggle = { onServiceToggle(!isServiceRunning) }
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SaltfishMetricCard("已授权应用", authorizedAppCount.toString(), theme, Modifier.weight(1f))
                        SaltfishMetricCard("运行时长", runningDuration, theme, Modifier.weight(1f))
                    }
                }
                item {
                    SaltfishInfoCard(
                        theme = theme,
                        rows = listOf(
                            "管理器版本" to managerVersion,
                            "设备型号" to deviceModel,
                            "安卓版本" to androidVersion
                        )
                    )
                }
                item {
                    Button(
                        onClick = onBottomAction,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(theme.cornerRadius.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = theme.primaryColor)
                    ) { Text("进入管理") }
                }
            }
        }
    }
}

@Composable
private fun SaltfishBanner(running: Boolean, theme: SaltfishTheme, onToggle: () -> Unit) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, theme.bannerImage) {
        value = withContext(Dispatchers.IO) {
            theme.bannerImage?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?.let { url -> runCatching { URL(url).openStream().use { stream -> BitmapFactory.decodeStream(stream) } }.getOrNull() }
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth().height(154.dp),
        shape = RoundedCornerShape(theme.cornerRadius.dp),
        colors = CardDefaults.cardColors(containerColor = theme.primaryColor),
        elevation = CardDefaults.cardElevation(theme.cardElevation.dp)
    ) {
        Box(Modifier.fillMaxSize()) {
            bitmap?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Row(
                Modifier.fillMaxSize().background(if (bitmap == null) theme.primaryColor.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.28f))
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Shell 服务状态", color = Color.White, fontSize = 13.sp)
                    Text(if (running) "运行中" else "未运行", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(if (running) "Shizuku 服务已连接" else "等待连接 Shizuku", color = Color.White.copy(alpha = 0.86f), fontSize = 12.sp)
                }
                Switch(checked = running, onCheckedChange = { onToggle() })
            }
        }
    }
}

@Composable
private fun SaltfishMetricCard(label: String, value: String, theme: SaltfishTheme, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.height(104.dp),
        shape = RoundedCornerShape(theme.cornerRadius.dp),
        colors = CardDefaults.cardColors(containerColor = theme.cardBg),
        elevation = CardDefaults.cardElevation(theme.cardElevation.dp)
    ) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.Center) {
            Text(label, color = theme.mutedTextColor, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Text(value, color = theme.textColor, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SaltfishInfoCard(theme: SaltfishTheme, rows: List<Pair<String, String>>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(theme.cornerRadius.dp),
        colors = CardDefaults.cardColors(containerColor = theme.cardBg),
        elevation = CardDefaults.cardElevation(theme.cardElevation.dp)
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            rows.forEachIndexed { index, row ->
                Row(
                    Modifier.fillMaxWidth().height(48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(row.first, color = theme.mutedTextColor, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(row.second, color = theme.textColor, fontSize = 13.sp)
                }
                if (index != rows.lastIndex) HorizontalDivider(color = theme.mutedTextColor.copy(alpha = 0.14f))
            }
        }
    }
}

enum class HomeTab(val title: String) {
    HOME("主页"), SHELL_PERMISSION("Shell 权限"), STATUS("状态"), SETTINGS("设置")
}

@Composable
private fun SaltfishTabBar(selected: HomeTab, theme: SaltfishTheme, onSelected: (HomeTab) -> Unit) {
    NavigationBar(containerColor = theme.cardBg) {
        HomeTab.entries.forEach { tab ->
            NavigationBarItem(
                selected = selected == tab,
                onClick = { onSelected(tab) },
                icon = { Text(when (tab) {
                    HomeTab.HOME -> "⌂"
                    HomeTab.SHELL_PERMISSION -> "⌘"
                    HomeTab.STATUS -> "◉"
                    HomeTab.SETTINGS -> "⚙"
                }, color = if (selected == tab) theme.primaryColor else theme.mutedTextColor) },
                label = { Text(tab.title, color = if (selected == tab) theme.primaryColor else theme.mutedTextColor) }
            )
        }
    }
}


@Composable
private fun SaltfishAccountAvatar(
    imageUrl: String?,
    loggedIn: Boolean,
    theme: SaltfishTheme
) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, imageUrl) {
        value = withContext(Dispatchers.IO) {
            imageUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?.let { url -> runCatching { URL(url).openStream().use { stream -> BitmapFactory.decodeStream(stream) } }.getOrNull() }
        }
    }
    Box(
        Modifier.size(36.dp)
            .background(theme.cardBg, RoundedCornerShape(50))
            .padding(2.dp),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            Image(bitmap!!.asImageBitmap(), "账号头像", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Text(
                if (loggedIn) (imageUrl?.takeIf { it.isNotBlank() }?.firstOrNull()?.uppercase() ?: "U") else "●",
                color = theme.primaryColor,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
