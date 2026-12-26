package com.sukisu.nova.ui.screen.home

import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.ShellUptimeMath
import com.sukisu.nova.adb.ShellPermissionManager
import com.sukisu.nova.adb.PermissionMonitor
import com.sukisu.nova.data.repository.AccountRepository
import com.sukisu.nova.ui.LocalMainPagerState
import com.sukisu.nova.ui.component.HomeCardStickerOverlays
import com.sukisu.nova.ui.component.miuix.AppCard
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import com.sukisu.nova.ui.theme.backgroundAwareColor
import com.sukisu.nova.ui.theme.isInDarkTheme
import com.sukisu.nova.ui.util.rememberShellActivationActive
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.HomeCardSticker
import com.sukisu.nova.ui.util.LocalCustomTexts
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.util.drawPainterCover
import com.sukisu.nova.ui.viewmodel.HomeViewModel
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.isDynamicColor
import top.yukonga.miuix.kmp.utils.PressFeedbackType

@Composable
fun HomePager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val mainPagerState = LocalMainPagerState.current
    val scope = rememberCoroutineScope()
    val themeCustomTexts = LocalCustomTexts.current
    val languageTag = LocaleHelper.getCurrentLanguage(context).ifBlank {
        context.resources.configuration.locales[0].toLanguageTag()
    }
    val localizedAppNameKey = when {
        languageTag.startsWith("zh-TW", ignoreCase = true) ||
            languageTag.startsWith("zh-HK", ignoreCase = true) ||
            languageTag.contains("Hant", ignoreCase = true) -> CustomTextKey.HOME_APP_NAME_ZH_TW
        languageTag.startsWith("zh", ignoreCase = true) -> CustomTextKey.HOME_APP_NAME_ZH_CN
        else -> CustomTextKey.HOME_APP_NAME_EN
    }
    val localizedThemeAppName = themeCustomTexts[localizedAppNameKey.key]?.trim().orEmpty()
    val genericThemeHomeTitle = themeCustomTexts[CustomTextKey.HOME_TITLE.key]?.trim().orEmpty()
    val themeAppName = localizedThemeAppName.ifBlank {
        if (languageTag.startsWith("zh", ignoreCase = true)) {
            stringResource(R.string.app_name)
        } else {
            genericThemeHomeTitle.ifBlank { stringResource(R.string.app_name) }
        }
    }
    val accountRepository = remember(context) { AccountRepository(context) }
    val accountSessions by accountRepository.sessions.collectAsState()
    val accountSession = remember(accountSessions) {
        accountSessions.values.firstOrNull { it.user.avatar?.isNotBlank() == true }
            ?: accountSessions.values.firstOrNull { it.activeAuthor?.avatarPath?.isNotBlank() == true }
            ?: accountSessions.values.firstOrNull()
    }
    val accountAvatar = remember(accountSession) {
        val session = accountSession ?: return@remember null
        // The theme-store account page renders the uploaded account avatar (user.avatar)
        // through account/api/preview; keep the home top bar in sync with that image.
        val path = session.user.avatar?.takeIf { it.isNotBlank() }
            ?: session.activeAuthor?.avatarPath?.takeIf { it.isNotBlank() }
            ?: return@remember null
        val absolute = path.startsWith("http://", ignoreCase = true) ||
            path.startsWith("https://", ignoreCase = true)
        val url = if (absolute) path else AccountRepository.accountPreviewUrl(session.baseUrl, path)
        url?.let { AvatarRequest(url = it, token = session.token.takeIf { _ -> !absolute }) }
    }
    // The account profile is edited on the theme-store website as well. Refresh
    // it on resume and whenever the home tab becomes visible so a newly uploaded
    // avatar/display name replaces the cached login snapshot on the top bar.
    val avatarRefreshScope = rememberCoroutineScope()
    var avatarRefreshedAt by remember { mutableLongStateOf(0L) }
    fun refreshAccountProfiles(force: Boolean = false) {
        if (accountSessions.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - avatarRefreshedAt < 6_000L) return
        avatarRefreshedAt = now
        val repositories = accountRepository
        val bases = accountSessions.keys.toList()
        avatarRefreshScope.launch {
            bases.forEach { base -> runCatching { repositories.refreshProfile(base) } }
        }
    }
    val homeViewModel = viewModel<HomeViewModel>()
    val homeLoadState by homeViewModel.uiState.collectAsState()
    var shellAuthorizedCount by remember { mutableIntStateOf(ShellPermissionManager.authorizedPackageCount(context)) }
    var shellSessionConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    var wasCurrentPage by remember { mutableStateOf(isCurrentPage) }
    LaunchedEffect(isCurrentPage, accountSessions.keys) {
        if (isCurrentPage) {
            shellSessionConnected = AdbSessionManager.isConnected()
            shellAuthorizedCount = ShellPermissionManager.authorizedPackageCount(context)
            homeViewModel.refresh()
            refreshAccountProfiles(force = true)
        }
        wasCurrentPage = isCurrentPage
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellSessionConnected = AdbSessionManager.isConnected()
        shellAuthorizedCount = ShellPermissionManager.authorizedPackageCount(context)
        refreshAccountProfiles()
        homeViewModel.onResume(isCurrentPage)
    }
    val authorizedAppCount = if (shellSessionConnected) shellAuthorizedCount.toString() else "—"
    val activationPrefs = remember { context.getSharedPreferences("saltfish_activation", 0) }
    val currentBootCount = remember {
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    }
    var activationStarted by remember { mutableLongStateOf(activationPrefs.getLong("activated_elapsed_realtime", 0L)) }
    var activationBootCount by remember { mutableIntStateOf(activationPrefs.getInt("activation_boot_count", -1)) }
    var activationAccumulated by remember { mutableLongStateOf(activationPrefs.getLong("uptime_accumulated_ms", 0L)) }
    // Only a verified ADB Shell (UID 2000) session counts as activated; never Root.
    val activationValid = rememberShellActivationActive()
    var showWirelessPrompt by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val pairingPrefs = context.getSharedPreferences("saltfish_adb_keys", 0)
        val savedPrefs = context.getSharedPreferences(AdbPairingService.SAVED_PREFS, 0)
        val transportPrefs = context.getSharedPreferences(AdbPairingService.PREFS, 0)
        val hasPairedKey = pairingPrefs.getBoolean("paired", false)
        val tcpMode = Build.VERSION.SDK_INT < Build.VERSION_CODES.R ||
            transportPrefs.getString(AdbPairingService.KEY_TRANSPORT, AdbPairingService.TRANSPORT_WIRELESS) ==
            AdbPairingService.TRANSPORT_TCP
        val hasSavedEndpoint = !savedPrefs.getString("host", null).isNullOrBlank()
        if ((hasPairedKey || tcpMode) && hasSavedEndpoint && !AdbSessionManager.isConnected() && !activationValid) {
            val wirelessOn = tcpMode || runCatching {
                Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
            }.getOrDefault(false)
            if (wirelessOn) {
                // Auto reconnect in the background using the saved endpoint.
                runCatching { ContextCompat.startForegroundService(context, AdbPairingService.reconnectIntent(context)) }
            } else {
                showWirelessPrompt = true
            }
        }
    }
    var permissionMonitorOff by remember { mutableStateOf(PermissionMonitor.shouldWarn(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionMonitorOff = PermissionMonitor.shouldWarn(context)
    }
    LaunchedEffect(activationValid, permissionMonitorOff) {
        if (!activationValid || !permissionMonitorOff) return@LaunchedEffect
        while (true) {
            permissionMonitorOff = PermissionMonitor.shouldWarn(context)
            if (!permissionMonitorOff) break
            delay(2_000L)
        }
    }
    DisposableEffect(activationPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "activated" || key == "backend") {
                shellSessionConnected = AdbSessionManager.isConnected()
            }
            if (key == null || key == "activated_elapsed_realtime") {
                activationStarted = activationPrefs.getLong("activated_elapsed_realtime", 0L)
            }
            if (key == null || key == "activation_boot_count") {
                activationBootCount = activationPrefs.getInt("activation_boot_count", -1)
            }
            if (key == null || key == "uptime_accumulated_ms") {
                activationAccumulated = activationPrefs.getLong("uptime_accumulated_ms", 0L)
            }
        }
        activationPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { activationPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var elapsedRealtimeNow by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val uptime = ShellUptimeMath.resolve(
        accumulated = activationAccumulated,
        started = if (activationValid) activationStarted else 0L,
        storedBoot = activationBootCount,
        currentBoot = currentBootCount,
        now = elapsedRealtimeNow,
    )
    LaunchedEffect(uptime.running) {
        if (!uptime.running) {
            elapsedRealtimeNow = SystemClock.elapsedRealtime()
        } else {
            while (true) {
                elapsedRealtimeNow = SystemClock.elapsedRealtime()
                delay(1_000)
            }
        }
    }
    val runtimeCompactText = if (uptime.elapsedMs <= 0L) "—" else {
        val elapsedSeconds = uptime.elapsedMs.coerceAtLeast(0L) / 1000L
        val days = elapsedSeconds / 86400L
        val hours = (elapsedSeconds % 86400L) / 3600L
        val minutes = (elapsedSeconds % 3600L) / 60L
        val seconds = elapsedSeconds % 60L
        if (days > 0) String.format("%d天%02d:%02d", days, hours, minutes)
        else String.format("%02d:%02d:%02d", hours, minutes, seconds)
    }
    val versionName = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "—"
    }.getOrDefault("—")
    val themeState = homeLoadState.content
    val themeCardImagePath = themeState?.homeCardImagePath.orEmpty()
        .takeIf { it.isNotEmpty() && File(it).isFile }.orEmpty()
    val themeInactiveCardImagePath = themeState?.homeCardImageInactivePath.orEmpty()
        .takeIf { it.isNotEmpty() && File(it).isFile }.orEmpty()
    val themeActiveCardImagePath = themeState?.homeCardImageActivePath.orEmpty()
        .takeIf { it.isNotEmpty() && File(it).isFile }.orEmpty()
    val heroImagePath = if (activationValid) {
        themeActiveCardImagePath.ifEmpty { themeCardImagePath }
    } else {
        themeInactiveCardImagePath.ifEmpty { themeCardImagePath }
    }
    val themeHideDecoration = themeState?.hideHomeCardDecoration ?: false
    val themeHideStatusText = themeState?.hideHomeCardStatusText ?: false
    val themeStickers = themeState?.homeCardStickers.orEmpty().filter { File(it.path).isFile }
    val uiMode = LocalUiMode.current
    val activePrimaryContainer = if (uiMode == UiMode.Miuix) MiuixTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.primaryContainer
    val activeOnPrimaryContainer = if (uiMode == UiMode.Miuix) MiuixTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
    val activeSecondaryContainer = if (uiMode == UiMode.Miuix) MiuixTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.secondaryContainer
    val activeOnSecondaryContainer = if (uiMode == UiMode.Miuix) MiuixTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSecondaryContainer

    Column(modifier = Modifier.fillMaxSize()) {
        // Pinned title row: scrolling the cards below never pushes the page title off-screen.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp,
                    bottom = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                themeAppName,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp),
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Surface(
                shape = RoundedCornerShape(50),
                color = backgroundAwareColor(activeSecondaryContainer)
            ) {
                Text(
                    "Beta",
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    color = activeOnSecondaryContainer,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { navigator.push(Route.ThemeAccount()) }) {
                val avatar = accountAvatar
                if (avatar != null) {
                    Surface(
                        modifier = Modifier.size(38.dp),
                        shape = CircleShape,
                        color = backgroundAwareColor(activeSecondaryContainer),
                    ) {
                        Image(
                            painter = rememberAsyncImagePainter(
                                ImageRequest.Builder(context)
                                    .data(avatar.url)
                                    .apply {
                                        avatar.token?.takeIf { it.isNotBlank() }?.let { token ->
                                            addHeader("Authorization", "Bearer $token")
                                        }
                                    }
                                    .crossfade(true)
                                    .build(),
                            ),
                            contentDescription = "主题商店账户头像",
                            modifier = Modifier.fillMaxSize().clip(CircleShape),
                            contentScale = ContentScale.Crop,
                        )
                    }
                } else {
                    Icon(Icons.Rounded.AccountCircle, contentDescription = "主题商店账户")
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = bottomInnerPadding + 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
        ShellHeroCard(
            activated = activationValid,
            versionName = versionName,
            imagePath = heroImagePath,
            hideDecoration = themeHideDecoration,
            hideStatusText = themeHideStatusText,
            stickers = themeStickers,
            onClick = { navigator.push(Route.Activation) },
        )

        if (!activationValid) {
            Button(
                onClick = { navigator.push(Route.Activation) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Wifi, contentDescription = null)
                Text("  " + stringResource(R.string.home_start_activation))
            }
        }

        if (activationValid && permissionMonitorOff) {
            Card(
                modifier = Modifier.fillMaxWidth().clickable {
                    PermissionMonitor.openDeveloperOptions(context)
                },
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = Color.White)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("禁止权限监控尚未开启", fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            "系统可能会拦截 ADB 授权命令，点击前往开发者选项打开“禁止权限监控”。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SmallStatTile(
                value = authorizedAppCount,
                label = stringResource(R.string.home_authorized_apps),
                modifier = Modifier.weight(1f),
            )
            SmallStatTile(
                value = runtimeCompactText,
                label = stringResource(R.string.home_runtime),
                modifier = Modifier.weight(1f),
            )
        }

        ThemeCard(
            modifier = Modifier.fillMaxWidth(),
            tint = null,
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.home_device_info), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                DeviceInfoRow(stringResource(R.string.home_manager_version_cn), versionName)
                DeviceInfoRow(stringResource(R.string.home_device_model_cn), Build.MODEL.ifBlank { "—" })
                DeviceInfoRow(stringResource(R.string.home_android_version_cn), "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            }
        }

        ThemeCard(
            modifier = Modifier.fillMaxWidth(),
            onClick = { navigator.push(Route.Donation) },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(shape = RoundedCornerShape(12.dp), color = activePrimaryContainer) {
                    Icon(Icons.Rounded.Favorite, contentDescription = null,
                        modifier = Modifier.padding(12.dp), tint = activeOnPrimaryContainer)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.donation_entry_title), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, color = LocalContentColor.current)
                    Text(stringResource(R.string.donation_entry_summary), style = MaterialTheme.typography.bodyMedium,
                        color = LocalContentColor.current.copy(alpha = 0.72f))
                }
            }
        }
    }
    }
    if (showWirelessPrompt) {
        AlertDialog(
            onDismissRequest = { showWirelessPrompt = false },
            title = { Text("无线调试未打开") },
            text = { Text("已保存过无线调试连接，但系统无线调试当前没有开启。打开系统“无线调试”后，应用会在后台自动连接。") },
            confirmButton = {
                Button(onClick = {
                    showWirelessPrompt = false
                    runCatching { context.startActivity(android.content.Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")) }
                        .onFailure { runCatching { context.startActivity(android.content.Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) } }
                }) { Text("去打开") }
            },
            dismissButton = { TextButton(onClick = { showWirelessPrompt = false }) { Text("稍后") } },
        )
    }
}

@Composable
private fun ShellHeroCard(
    activated: Boolean,
    versionName: String,
    imagePath: String,
    hideDecoration: Boolean,
    hideStatusText: Boolean,
    stickers: List<HomeCardSticker>,
    onClick: () -> Unit,
) {
    when (LocalUiMode.current) {
        UiMode.Miuix -> MiuixShellHeroCard(
            activated, versionName, imagePath, hideDecoration, hideStatusText, stickers, onClick,
        )
        UiMode.Material -> MaterialShellHeroCard(
            activated, versionName, imagePath, hideDecoration, hideStatusText, stickers, onClick,
        )
    }
}

@Composable
private fun rememberCardImagePainter(path: String) = path
    .takeIf { it.isNotEmpty() && File(it).isFile }
    ?.let { file ->
        rememberAsyncImagePainter(
            model = ImageRequest.Builder(LocalContext.current)
                .data(file)
                .crossfade(true)
                .build(),
            contentScale = ContentScale.Crop,
        )
    }

@Composable
private fun MaterialShellHeroCard(
    activated: Boolean,
    versionName: String,
    imagePath: String,
    hideDecoration: Boolean,
    hideStatusText: Boolean,
    stickers: List<HomeCardSticker>,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val heroShape = RoundedCornerShape(26.dp)
    val cardImagePainter = rememberCardImagePainter(imagePath)
    val hasCardImage = cardImagePainter != null
    val hideRings = hasCardImage && hideDecoration
    val hideVersion = hasCardImage && hideStatusText
    val containerColor = if (activated) colors.primaryContainer else colors.primary
    val contentColor = if (hasCardImage) colors.onPrimary else {
        if (activated) colors.onPrimaryContainer else colors.onPrimary
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(152.dp)
            .clip(heroShape)
            .then(
                if (cardImagePainter != null) Modifier.drawPainterCover(cardImagePainter) else Modifier
            ),
        shape = heroShape,
        color = if (hasCardImage) Color.Transparent else backgroundAwareColor(containerColor),
        contentColor = contentColor,
        shadowElevation = 12.dp,
        onClick = onClick,
    ) {
        BoxWithConstraints(
            modifier = if (hideRings) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxSize()
                    .drawBehind { drawHeroRings(contentColor.copy(alpha = 0.16f)) }
            }
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                if (activated) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HeroTag("Shell", colors.onPrimary, colors.primary)
                    }
                }
                Column {
                    Text(
                        text = stringResource(if (activated) R.string.home_working else R.string.home_shell_not_activated),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Black,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!hideVersion) {
                        Text(
                            text = versionName,
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = contentColor.copy(alpha = 0.82f),
                        )
                    }
                }
            }
            HomeCardStickerOverlays(
                stickers = stickers,
                cardWidth = maxWidth,
            )
        }
    }
}

@Composable
private fun MiuixShellHeroCard(
    activated: Boolean,
    versionName: String,
    imagePath: String,
    hideDecoration: Boolean,
    hideStatusText: Boolean,
    stickers: List<HomeCardSticker>,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val isDark = isInDarkTheme()
    val dynamicColor = isDynamicColor
    val heroColor = when {
        activated -> colors.primaryContainer
        dynamicColor -> colors.secondaryContainer
        isDark -> Color(0xFF1A3825)
        else -> Color(0xFFDFFAE4)
    }
    val accentColor = if (dynamicColor) colors.primary else Color(0xFF36D167)
    val accentContent = if (dynamicColor) colors.onPrimary else Color.White
    val cardImagePainter = rememberCardImagePainter(imagePath)
    val hasCardImage = cardImagePainter != null
    val heroContentColor = if (hasCardImage) colors.onSurface else if (activated) {
        colors.onPrimaryContainer
    } else {
        colors.onSurface
    }
    val hideDecorationIcon = hasCardImage && hideDecoration
    val hideVersion = hasCardImage && hideStatusText
    val heroShape = RoundedCornerShape(MiuixCardDefaults.CornerRadius)

    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .height(172.dp)
            .shadow(10.dp, heroShape, clip = false)
            .clip(heroShape)
            .then(
                if (cardImagePainter != null) Modifier.drawPainterCover(cardImagePainter) else Modifier
            ),
        cornerRadius = MiuixCardDefaults.CornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = MiuixCardDefaults.defaultColors(
            color = if (hasCardImage) Color.Transparent else backgroundAwareColor(heroColor),
            contentColor = heroContentColor,
        ),
        pressFeedbackType = PressFeedbackType.Tilt,
        showIndication = true,
        onClick = onClick,
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            if (!hideDecorationIcon) {
                Icon(
                    imageVector = if (activated) Icons.Rounded.CheckCircleOutline else Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 20.dp, y = 22.dp)
                        .size(112.dp),
                    tint = if (activated) {
                        accentColor.copy(alpha = if (dynamicColor) 0.8f else 1f)
                    } else {
                        colors.onSurface.copy(alpha = 0.20f)
                    },
                )
            }
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                if (activated) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        HeroTag("Shell", accentColor, accentContent)
                    }
                }
                Column {
                    Text(
                        text = stringResource(if (activated) R.string.home_working else R.string.home_shell_not_activated),
                        fontSize = 30.sp,
                        lineHeight = 36.sp,
                        fontWeight = FontWeight.Bold,
                        color = heroContentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!hideVersion) {
                        Text(
                            text = versionName,
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = heroContentColor.copy(alpha = 0.78f),
                        )
                    }
                }
            }
            HomeCardStickerOverlays(
                stickers = stickers,
                cardWidth = maxWidth,
            )
        }
    }
}

@Composable
private fun SmallStatTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    ThemeCard(
        modifier = modifier.height(88.dp),
        shapeRadius = 22.dp,
        elevation = 5.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.ExtraBold,
                color = LocalContentColor.current,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = LocalContentColor.current.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun ThemeCard(
    modifier: Modifier = Modifier,
    tint: Color? = null,
    contentTint: Color? = null,
    shapeRadius: Dp = 22.dp,
    elevation: Dp = 4.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    when (LocalUiMode.current) {
        UiMode.Miuix -> {
            val colors = MiuixTheme.colorScheme
            val background = tint ?: colors.surfaceContainer
            val foreground = contentTint ?: colors.onSurface
            val shape = RoundedCornerShape(shapeRadius)
            AppCard(
                modifier = modifier.shadow(3.dp, shape, clip = false).clip(shape),
                cornerRadius = shapeRadius,
                insideMargin = PaddingValues(0.dp),
                colors = MiuixCardDefaults.defaultColors(
                    color = backgroundAwareColor(background),
                    contentColor = foreground,
                ),
                pressFeedbackType = if (onClick != null) PressFeedbackType.Tilt else PressFeedbackType.None,
                showIndication = onClick != null,
                onClick = onClick,
            ) {
                CompositionLocalProvider(LocalContentColor provides foreground) {
                    content()
                }
            }
        }
        UiMode.Material -> {
            val colors = MaterialTheme.colorScheme
            val background = tint ?: colors.surfaceBright
            val foreground = contentTint ?: colors.onSurface
            val shape = RoundedCornerShape(shapeRadius)
            val containerColor = backgroundAwareColor(background)
            if (onClick != null) {
                Card(
                    modifier = modifier,
                    shape = shape,
                    onClick = onClick,
                    elevation = CardDefaults.cardElevation(
                        defaultElevation = elevation,
                        pressedElevation = 2.dp,
                    ),
                    colors = CardDefaults.cardColors(
                        containerColor = containerColor,
                        contentColor = foreground,
                    ),
                ) {
                    CompositionLocalProvider(LocalContentColor provides foreground) {
                        content()
                    }
                }
            } else {
                Card(
                    modifier = modifier,
                    shape = shape,
                    elevation = CardDefaults.cardElevation(defaultElevation = elevation),
                    colors = CardDefaults.cardColors(
                        containerColor = containerColor,
                        contentColor = foreground,
                    ),
                ) {
                    CompositionLocalProvider(LocalContentColor provides foreground) {
                        content()
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroTag(label: String, background: Color, content: Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = background) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            color = content,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun DrawScope.drawHeroRings(color: Color) {
    val center = Offset(size.width - 26.dp.toPx(), 26.dp.toPx())
    val stroke = 1.5.dp.toPx()
    drawCircle(color = color, radius = 84.dp.toPx(), center = center, style = Stroke(stroke))
    drawCircle(
        color = color,
        radius = 60.dp.toPx(),
        center = center,
        style = Stroke(
            stroke,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 6.dp.toPx())),
        ),
    )
    drawCircle(color = color, radius = 36.dp.toPx(), center = center, style = Stroke(stroke))
    drawCircle(color = color, radius = 10.dp.toPx(), center = center)
}

@Composable
private fun DeviceInfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

private data class AvatarRequest(val url: String, val token: String?)
