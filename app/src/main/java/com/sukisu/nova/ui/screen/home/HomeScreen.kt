package com.sukisu.nova.ui.screen.home

import android.os.Build
import android.os.SystemClock
import android.provider.Settings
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
import androidx.compose.material.icons.rounded.Home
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellMonitor
import com.sukisu.nova.adb.ShellUptimeMath
import com.sukisu.nova.adb.ShellPermissionManager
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
    val homeViewModel = viewModel<HomeViewModel>()
    val homeLoadState by homeViewModel.uiState.collectAsState()
    var shellAuthorizedCount by remember { mutableIntStateOf(ShellPermissionManager.authorizedPackageCount(context)) }
    var shellSessionConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    var wasCurrentPage by remember { mutableStateOf(isCurrentPage) }
    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) {
            shellSessionConnected = AdbSessionManager.isConnected()
            if (shellSessionConnected) ShellMonitor.start(context)
            shellAuthorizedCount = ShellPermissionManager.authorizedPackageCount(context)
            homeViewModel.refresh()
        }
        wasCurrentPage = isCurrentPage
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellSessionConnected = AdbSessionManager.isConnected()
        if (shellSessionConnected) ShellMonitor.start(context)
        shellAuthorizedCount = ShellPermissionManager.authorizedPackageCount(context)
        homeViewModel.onResume(isCurrentPage)
    }
    val authorizedAppCount = if (shellSessionConnected) shellAuthorizedCount.toString() else "—"
    val activationPrefs = remember { context.getSharedPreferences("saltfish_activation", 0) }
    val currentBootCount = remember {
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
    }
    var activationEnabled by remember { mutableStateOf(activationPrefs.getBoolean("activated", false)) }
    var activationBackend by remember { mutableStateOf(activationPrefs.getString("backend", "").orEmpty()) }
    var activationStarted by remember { mutableLongStateOf(activationPrefs.getLong("activated_elapsed_realtime", 0L)) }
    var activationBootCount by remember { mutableIntStateOf(activationPrefs.getInt("activation_boot_count", -1)) }
    var activationAccumulated by remember { mutableLongStateOf(activationPrefs.getLong("uptime_accumulated_ms", 0L)) }
    val backendValid = when (activationBackend) {
        "root" -> true
        "adb_shell" -> AdbSessionManager.isConnected()
        else -> false
    }
    val activationValid = activationEnabled && backendValid && activationStarted > 0L &&
        activationStarted <= SystemClock.elapsedRealtime() &&
        ((currentBootCount < 0 && activationBootCount < 0) || activationBootCount == currentBootCount)
    DisposableEffect(activationPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "activated" || key == "backend") {
                shellSessionConnected = AdbSessionManager.isConnected()
            }
            if (key == null || key == "activated") {
                activationEnabled = activationPrefs.getBoolean("activated", false)
            }
            if (key == null || key == "backend") {
                activationBackend = activationPrefs.getString("backend", "").orEmpty()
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 48.dp, bottom = bottomInnerPadding + 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = backgroundAwareColor(activePrimaryContainer)
            ) {
                Icon(
                    Icons.Rounded.Home,
                    contentDescription = null,
                    modifier = Modifier.padding(9.dp),
                    tint = activeOnPrimaryContainer
                )
            }
            Text(
                themeAppName,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp),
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
            IconButton(onClick = { navigator.push(Route.About) }) {
                Icon(Icons.Rounded.AccountCircle, contentDescription = stringResource(R.string.about))
            }
        }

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
            SmallStatTile(
                value = if (activationValid) "2000" else "—",
                label = "Shell UID",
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
private fun ThemeCard(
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
fun ShellPermissionsPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    var apps by remember { mutableStateOf<List<ShellPermissionManager.AppItem>>(emptyList()) }
    var loadingApps by remember { mutableStateOf(false) }
    var appsError by remember { mutableStateOf<String?>(null) }
    var selectedApp by remember { mutableStateOf<ShellPermissionManager.AppItem?>(null) }
    var permissions by remember { mutableStateOf<List<ShellPermissionManager.PermissionState>>(emptyList()) }
    var permissionsLoading by remember { mutableStateOf(false) }
    var actionPermission by remember { mutableStateOf<String?>(null) }
    var dialogMessage by remember { mutableStateOf<String?>(null) }

    fun refreshConnection() {
        shellConnected = AdbSessionManager.isConnected()
        if (shellConnected) ShellMonitor.start(context)
    }

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) refreshConnection()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refreshConnection() }

    LaunchedEffect(shellConnected, isCurrentPage) {
        if (!shellConnected || !isCurrentPage) {
            apps = emptyList()
            return@LaunchedEffect
        }
        loadingApps = true
        appsError = null
        val result = runCatching { ShellPermissionManager.listUserApps(context) }
        result.onSuccess { apps = it }
        result.onFailure { appsError = it.message ?: "读取应用列表失败" }
        loadingApps = false
    }

    LaunchedEffect(selectedApp) {
        val app = selectedApp ?: return@LaunchedEffect
        permissionsLoading = true
        dialogMessage = null
        permissions = ShellPermissionManager.loadPermissionStates(context, app.packageName)
        permissionsLoading = false
    }

    selectedApp?.let { app ->
        AlertDialog(
            onDismissRequest = { if (actionPermission == null) selectedApp = null },
            title = {
                Column {
                    Text(app.label, fontWeight = FontWeight.Bold)
                    Text(app.packageName, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (permissionsLoading) {
                        Text("正在读取权限状态…")
                    } else if (permissions.isEmpty()) {
                        Text("该应用没有可管理的运行时权限。")
                    } else {
                        permissions.forEach { state ->
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                )
                            ) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(state.label, fontWeight = FontWeight.SemiBold)
                                    Text(state.permission, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            if (state.granted) "已授予" else "未授予",
                                            color = if (state.granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (state.granted) {
                                            OutlinedButton(
                                                enabled = actionPermission == null,
                                                onClick = {
                                                    actionPermission = state.permission
                                                    dialogMessage = null
                                                    scope.launch {
                                                        val result = ShellPermissionManager.setPermission(
                                                            context, app.packageName, state.permission, false
                                                        )
                                                        dialogMessage = result.fold(
                                                            onSuccess = { "已撤销 ${state.label}" },
                                                            onFailure = { "撤销失败：${it.message.orEmpty()}" },
                                                        )
                                                        permissions = ShellPermissionManager.loadPermissionStates(context, app.packageName)
                                                        actionPermission = null
                                                    }
                                                },
                                            ) { Text("撤销") }
                                        } else {
                                            Button(
                                                enabled = actionPermission == null,
                                                onClick = {
                                                    actionPermission = state.permission
                                                    dialogMessage = null
                                                    scope.launch {
                                                        val result = ShellPermissionManager.setPermission(
                                                            context, app.packageName, state.permission, true
                                                        )
                                                        dialogMessage = result.fold(
                                                            onSuccess = { "已真实授予 ${state.label}" },
                                                            onFailure = { "获取失败：${it.message.orEmpty()}" },
                                                        )
                                                        permissions = ShellPermissionManager.loadPermissionStates(context, app.packageName)
                                                        actionPermission = null
                                                    }
                                                },
                                            ) { Text(if (actionPermission == state.permission) "处理中…" else "获取权限") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    dialogMessage?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedApp = null }, enabled = actionPermission == null) { Text("关闭") }
            },
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 18.dp, bottom = bottomInnerPadding + 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.home_shell_permissions), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Rounded.Security,
                        contentDescription = null,
                        tint = if (shellConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(if (shellConnected) R.string.home_shell_permission_granted else R.string.home_shell_session_missing),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (shellConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    stringResource(if (shellConnected) R.string.home_shell_permission_verified else R.string.home_shell_permission_rule),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!shellConnected) {
                    Button(onClick = { navigator.push(Route.Activation) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.home_grant_shell_permission))
                    }
                } else {
                    Text(
                        "当前会话 UID 2000，可直接为第三方应用执行 pm grant / pm revoke。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (shellConnected) {
            Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("应用权限管理", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "选择应用后可为它真实获取或撤销运行时权限，结果会写入监控终端。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (loadingApps) {
                        Text("正在读取已安装应用…", style = MaterialTheme.typography.bodySmall)
                    } else if (appsError != null) {
                        Text("读取失败：$appsError", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    } else if (apps.isEmpty()) {
                        Text("没有可管理的第三方应用。", style = MaterialTheme.typography.bodySmall)
                    } else {
                        apps.forEach { app ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { selectedApp = app }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("管理 ›", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StatusPager(
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    val monitorEntries by ShellMonitor.entries.collectAsState()
    val monitorRunning by ShellMonitor.running.collectAsState()

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) {
            shellConnected = AdbSessionManager.isConnected()
            if (shellConnected) ShellMonitor.start(context)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellConnected = AdbSessionManager.isConnected()
        if (shellConnected) ShellMonitor.start(context)
    }
    LaunchedEffect(Unit) {
        while (true) {
            shellConnected = AdbSessionManager.isConnected()
            if (shellConnected) ShellMonitor.start(context)
            delay(1_000L)
        }
    }

    val logLines = remember(monitorEntries) {
        monitorEntries.asReversed().map { entry ->
            val time = ShellMonitor.formatTime(entry.timestamp)
            val pkg = entry.packageName
                ?.takeIf { it.isNotBlank() && !entry.message.contains(it) }
                ?.let { " · $it" }
                .orEmpty()
            "$time [${entry.kind}] ${entry.message}$pkg"
        }
    }
    val textColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val textShadow = Shadow(
        color = Color.Black.copy(alpha = 0.42f),
        offset = Offset(0f, 1f),
        blurRadius = 4f,
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp)
            .padding(
                top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 22.dp,
                bottom = bottomInnerPadding + 16.dp,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "监控终端",
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    shadow = textShadow,
                ),
                color = textColor,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (shellConnected) "● 已连接" else "○ 未连接",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    shadow = textShadow,
                ),
                color = if (shellConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = buildString {
                    append("${monitorEntries.size} 条记录")
                    if (monitorRunning) append(" · 持续监测中")
                },
                style = MaterialTheme.typography.bodySmall.copy(shadow = textShadow),
                color = mutedColor,
            )
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { ShellMonitor.clear() },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("清空", color = mutedColor, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (monitorEntries.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "还没有任何记录",
                    style = MaterialTheme.typography.bodyLarge.copy(shadow = textShadow),
                    color = mutedColor,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                logLines.forEach { line ->
                    Text(
                        text = line,
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 17.sp,
                            shadow = textShadow,
                        ),
                        color = textColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceInfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}