package com.sukisu.nova.ui.screen.home

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.toArgb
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
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ActivationResult
import com.sukisu.nova.adbplugin.AdbPluginManager
import com.sukisu.nova.adbplugin.PluginUpdateChecker
import com.sukisu.nova.adb.ShellMode
import com.sukisu.nova.adb.ShellModeDetector
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.adb.ShellUptimeMath
import com.sukisu.nova.adb.ShellPermissionManager
import com.sukisu.nova.adb.StellarCompatService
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    // Only a verified ADB Shell (UID 2000) or real Root transport counts as activated.
    val activationValid = rememberShellActivationActive()
    var shellMode by remember { mutableStateOf(ShellMode.ADB) }
    LaunchedEffect(activationValid, shellSessionConnected) {
        if (!activationValid || !shellSessionConnected) {
            shellMode = ShellMode.ADB
            return@LaunchedEffect
        }
        while (true) {
            // Auto-scan: permanent root -> Root, temporary root -> 越狱模式, otherwise ADB.
            shellMode = withContext(Dispatchers.IO) { ShellModeDetector.detect(context, force = false) }
            delay(8_000L)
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
    var adbServiceVersion by remember { mutableStateOf(AdbPluginManager.installedVersionName()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        adbServiceVersion = AdbPluginManager.installedVersionName()
    }
    var pluginPromptVisible by remember { mutableStateOf(false) }
    var pluginInstalling by remember { mutableStateOf(false) }
    var pluginPromptText by remember { mutableStateOf("") }
    var pluginPromptError by remember { mutableStateOf<String?>(null) }
    var stopServiceDialogVisible by remember { mutableStateOf(false) }
    var stoppingService by remember { mutableStateOf(false) }
    val pluginActivationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            runCatching { ActivationResult.apply(context, result.data!!) }
        }
        shellSessionConnected = AdbSessionManager.isConnected()
        adbServiceVersion = AdbPluginManager.installedVersionName()
    }
    val hostThemeBackgroundPath = LocalBackgroundImagePath.current
    val hostThemeColorScheme = MaterialTheme.colorScheme
    val hostThemeDark = isInDarkTheme()
    fun launchPluginActivation() {
        val intent = Intent().setClassName(
            AdbPluginManager.PLUGIN_PACKAGE,
            "com.sukisu.nova.adbplugin.ActivationActivity",
        )
        // 把主应用当前主题背景与配色传给独立插件，使插件页面自动沿用宿主主题。
        val backgroundPath = hostThemeBackgroundPath
        if (backgroundPath.isNotBlank() && File(backgroundPath).isFile) {
            runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${BuildConfig.APPLICATION_ID}.fileprovider",
                    File(backgroundPath),
                )
                intent.putExtra("saltfish_theme_background_uri", uri.toString())
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.grantUriPermission(
                    AdbPluginManager.PLUGIN_PACKAGE,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        val scheme = hostThemeColorScheme
        intent.putExtra("saltfish_theme_primary", scheme.primary.toArgb())
        intent.putExtra("saltfish_theme_surface", scheme.surface.toArgb())
        intent.putExtra("saltfish_theme_on_surface", scheme.onSurface.toArgb())
        intent.putExtra("saltfish_theme_on_surface_variant", scheme.onSurfaceVariant.toArgb())
        intent.putExtra("saltfish_theme_dark", hostThemeDark)
        runCatching { pluginActivationLauncher.launch(intent) }.onFailure {
            pluginPromptVisible = true
            pluginPromptText = ""
            pluginPromptError = "无法打开插件激活页：${it.message ?: "请重新安装插件"}"
        }
    }
    fun openActivationEntry() {
        // 成功激活后不允许再次打开 ADB 插件激活页；必须先通过首页关机按钮停止服务。
        val activationPrefs = context.getSharedPreferences(ShellUptime.PREFS, 0)
        if (activationValid || activationPrefs.getBoolean("activated", false)) {
            Toast.makeText(context, "服务运行中，请先点击停止服务按钮停止服务", Toast.LENGTH_SHORT).show()
            return
        }
        val compatError = AdbPluginManager.quickCompatibilityError()
        if (compatError == 0) {
            launchPluginActivation()
        } else {
            pluginPromptVisible = true
            pluginPromptText = ""
            pluginPromptError = null
        }
    }
    fun stopShellService() {
        if (stoppingService) return
        stoppingService = true
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { StellarCompatService.stop(context) }
                runCatching { AdbSessionManager.close() }
                runCatching { AdbPluginManager.shutdownBlocking(4000L) }
                val prefs = context.getSharedPreferences(ShellUptime.PREFS, 0)
                runCatching { ShellUptime.reset(prefs) }
                prefs.edit()
                    .putBoolean("activated", false)
                    .putBoolean("root_via_plugin", false)
                    .putString("backend", "adb_shell")
                    .putInt("shell_uid", -1)
                    .remove("transport")
                    .remove("last_method")
                    .apply()
            }
            stoppingService = false
            stopServiceDialogVisible = false
            shellSessionConnected = AdbSessionManager.isConnected()
            adbServiceVersion = AdbPluginManager.installedVersionName()
            Toast.makeText(context, "服务已停止", Toast.LENGTH_SHORT).show()
        }
    }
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
            mode = shellMode,
            versionName = versionName,
            imagePath = heroImagePath,
            hideDecoration = themeHideDecoration,
            hideStatusText = themeHideStatusText,
            stickers = themeStickers,
            onClick = { if (!activationValid) openActivationEntry() },
            onStopClick = { stopServiceDialogVisible = true },
        )

        if (!activationValid) {
            Button(
                onClick = { openActivationEntry() },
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
        }

        ThemeCard(
            modifier = Modifier.fillMaxWidth(),
            tint = null,
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.home_device_info), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                DeviceInfoRow(stringResource(R.string.home_manager_version_cn), versionName)
                DeviceInfoRow(stringResource(R.string.home_adb_service_version), adbServiceVersion)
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
                Surface(shape = RoundedCornerShape(12.dp), color = backgroundAwareColor(activePrimaryContainer)) {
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

    if (pluginPromptVisible) {
        AlertDialog(
            onDismissRequest = {
                if (!pluginInstalling) {
                    pluginPromptVisible = false
                    pluginPromptError = null
                }
            },
            title = { Text(if (AdbPluginManager.isInstalled()) "需要更新 ADB 服务插件" else "需要下载 ADB 服务插件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "激活方式选择页与全部无线调试流程已迁移到「咸鱼 ADB 服务插件」。请先下载并安装插件，安装完成后返回主页，再次点击卡片即可进入插件激活页。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (pluginPromptText.isNotBlank()) {
                        Text(pluginPromptText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    pluginPromptError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                if (!pluginInstalling) {
                    TextButton(onClick = {
                        pluginInstalling = true
                        pluginPromptError = null
                        pluginPromptText = "正在获取插件清单并校验下载…"
                        scope.launch {
                            val remote = PluginUpdateChecker.check().getOrNull()
                            val result = if (remote != null) {
                                AdbPluginManager.downloadAndInstallPlugin(remote)
                            } else {
                                AdbPluginManager.downloadAndInstallPlugin()
                            }
                            result.onSuccess {
                                pluginPromptText = "插件已下载并校验，已调起系统安装器；安装完成后返回主页再次点击卡片"
                            }.onFailure {
                                pluginPromptError = it.message ?: "插件下载或安装失败"
                                pluginPromptText = ""
                            }
                            pluginInstalling = false
                            adbServiceVersion = AdbPluginManager.installedVersionName()
                        }
                    }) {
                        Text(if (AdbPluginManager.isInstalled()) "更新并安装" else "下载并安装")
                    }
                }
            },
            dismissButton = {
                if (!pluginInstalling) {
                    TextButton(onClick = {
                        pluginPromptVisible = false
                        pluginPromptError = null
                    }) { Text("取消") }
                }
            },
        )
    }
    if (stopServiceDialogVisible) {
        AlertDialog(
            onDismissRequest = { if (!stoppingService) stopServiceDialogVisible = false },
            title = { Text("是否停止服务") },
            text = {
                Text("确定后将断开 Shell 权限并停止 ADB 插件后台服务。停止服务后才能再次打开 ADB 插件重新激活。")
            },
            confirmButton = {
                TextButton(
                    onClick = { stopShellService() },
                    enabled = !stoppingService,
                ) { Text(if (stoppingService) "正在停止…" else "确定") }
            },
            dismissButton = {
                TextButton(
                    onClick = { stopServiceDialogVisible = false },
                    enabled = !stoppingService,
                ) { Text("取消") }
            },
        )
    }

}

@Composable
private fun ShellHeroCard(
    activated: Boolean,
    mode: ShellMode,
    versionName: String,
    imagePath: String,
    hideDecoration: Boolean,
    hideStatusText: Boolean,
    stickers: List<HomeCardSticker>,
    onClick: () -> Unit,
    onStopClick: () -> Unit,
) {
    when (LocalUiMode.current) {
        UiMode.Miuix -> MiuixShellHeroCard(
            activated, mode, versionName, imagePath, hideDecoration, hideStatusText, stickers, onClick, onStopClick,
        )
        UiMode.Material -> MaterialShellHeroCard(
            activated, mode, versionName, imagePath, hideDecoration, hideStatusText, stickers, onClick, onStopClick,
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
    mode: ShellMode,
    versionName: String,
    imagePath: String,
    hideDecoration: Boolean,
    hideStatusText: Boolean,
    stickers: List<HomeCardSticker>,
    onClick: () -> Unit,
    onStopClick: () -> Unit,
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
        shadowElevation = 0.dp,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        HeroTag("Shell", colors.onPrimary, colors.primary)
                        HeroTag(mode.label, Color(0xFFE5484D), Color.White)
                        Spacer(Modifier.weight(1f))
                        HeroStopButton(onStopClick)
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
    mode: ShellMode,
    versionName: String,
    imagePath: String,
    hideDecoration: Boolean,
    hideStatusText: Boolean,
    stickers: List<HomeCardSticker>,
    onClick: () -> Unit,
    onStopClick: () -> Unit,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        HeroTag("Shell", accentColor, accentContent)
                        HeroTag(mode.label, Color(0xFFE5484D), Color.White)
                        Spacer(Modifier.weight(1f))
                        HeroStopButton(onStopClick)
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
    // Deliberately a plain Box instead of Miuix Card / Material Card:
    // Miuix's squircle background and the elevation/shadow layer produced a
    // second, inset light rectangle on some OEM Android 12 builds (RMX3571).
    // A single rounded background keeps the card fully translucent and lets the
    // page wallpaper show through the whole surface.
    val uiMode = LocalUiMode.current
    val shape = RoundedCornerShape(shapeRadius)
    val background = when (uiMode) {
        UiMode.Miuix -> tint ?: MiuixTheme.colorScheme.surfaceContainer
        UiMode.Material -> tint ?: MaterialTheme.colorScheme.surfaceBright
    }
    val foreground = contentTint ?: when (uiMode) {
        UiMode.Miuix -> MiuixTheme.colorScheme.onSurface
        UiMode.Material -> MaterialTheme.colorScheme.onSurface
    }
    val containerColor = backgroundAwareColor(background)
    Box(
        modifier = modifier
            .clip(shape)
            .background(containerColor, shape)
            .then(
                if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            ),
        propagateMinConstraints = true,
    ) {
        CompositionLocalProvider(LocalContentColor provides foreground) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
        }
    }
}

@Composable
private fun HeroStopButton(onClick: () -> Unit) {
    Surface(
        modifier = Modifier.size(34.dp),
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.28f),
        contentColor = Color.White,
        onClick = onClick,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.PowerSettingsNew,
                contentDescription = "停止服务",
                modifier = Modifier.size(20.dp),
                tint = Color.White,
            )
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
