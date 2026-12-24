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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.CheckCircle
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellMonitor
import com.sukisu.nova.adb.ShellPermissionManager
import com.sukisu.nova.ui.LocalMainPagerState
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.LocalCustomTexts
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.viewmodel.HomeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
        }
        activationPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { activationPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var elapsedRealtimeNow by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(activationValid, activationStarted) {
        if (!activationValid) {
            elapsedRealtimeNow = SystemClock.elapsedRealtime()
        } else {
            while (true) {
                elapsedRealtimeNow = SystemClock.elapsedRealtime()
                delay(1_000)
            }
        }
    }
    val runtimeText = if (!activationValid) "—" else {
        val elapsedSeconds = ((elapsedRealtimeNow - activationStarted).coerceAtLeast(0L)) / 1000L
        val days = elapsedSeconds / 86400L
        val hours = (elapsedSeconds % 86400L) / 3600L
        val minutes = (elapsedSeconds % 3600L) / 60L
        val seconds = elapsedSeconds % 60L
        stringResource(R.string.home_runtime_elapsed, days, hours, minutes, seconds)
    }
    val versionName = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "—"
    }.getOrDefault("—")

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
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Icon(
                    Icons.Rounded.Home,
                    contentDescription = null,
                    modifier = Modifier.padding(9.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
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
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Text(
                    "Beta",
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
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

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(
                modifier = Modifier.weight(1f).aspectRatio(1f),
                shape = RoundedCornerShape(20.dp),
                onClick = { scope.launch { mainPagerState.animateToPage(1) } },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.AdminPanelSettings, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.home_authorized_apps), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        authorizedAppCount,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Card(
                modifier = Modifier.weight(1f).aspectRatio(1f),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.home_runtime), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Text(runtimeText, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, maxLines = 3)
                }
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.home_device_info), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                DeviceInfoRow(stringResource(R.string.home_manager_version_cn), versionName)
                DeviceInfoRow(stringResource(R.string.home_device_model_cn), Build.MODEL.ifBlank { "—" })
                DeviceInfoRow(stringResource(R.string.home_android_version_cn), "Android ${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）")
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            onClick = { navigator.push(Route.Donation) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                    Icon(Icons.Rounded.Favorite, contentDescription = null,
                        modifier = Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onPrimary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.donation_entry_title), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(stringResource(R.string.donation_entry_summary), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
    }
}

@Composable
private fun ShellHeroCard(
    activated: Boolean,
    versionName: String,
    onClick: () -> Unit,
) {
    when (LocalUiMode.current) {
        UiMode.Miuix -> MiuixShellHeroCard(activated, versionName, onClick)
        UiMode.Material -> MaterialShellHeroCard(activated, versionName, onClick)
    }
}

@Composable
private fun MaterialShellHeroCard(
    activated: Boolean,
    versionName: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(26.dp)
    Card(
        modifier = Modifier.fillMaxWidth().height(148.dp),
        shape = shape,
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = colors.primary,
            contentColor = colors.onPrimary,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawHeroRings(colors.onPrimary.copy(alpha = 0.16f)) }
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HeroTag("Shell", colors.onPrimary, colors.primary)
                    HeroTag(stringResource(R.string.home_lkm_custom), colors.tertiaryContainer, colors.onTertiaryContainer)
                }
                Column {
                    Text(
                        text = stringResource(if (activated) R.string.home_working else R.string.home_shell_not_activated),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.Black,
                        color = colors.onPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = versionName,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = colors.onPrimary.copy(alpha = 0.82f),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixShellHeroCard(
    activated: Boolean,
    versionName: String,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val heroColor = colors.secondaryContainer
    val accentColor = colors.primary
    val accentContent = colors.onPrimary
    val tagBackground = colors.tertiaryContainer
    val tagContent = colors.onTertiaryContainer
    Card(
        modifier = Modifier.fillMaxWidth().height(168.dp),
        shape = RoundedCornerShape(20.dp),
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = heroColor,
            contentColor = colors.onSurface,
        ),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = if (activated) Icons.Rounded.CheckCircle else Icons.Rounded.PowerSettingsNew,
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 22.dp, y = 22.dp)
                    .size(112.dp),
                tint = (if (activated) accentColor else colors.onSurface.copy(alpha = 0.28f)).copy(alpha = 0.82f),
            )
            Column(
                modifier = Modifier.fillMaxSize().padding(14.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    HeroTag("Shell", accentColor, accentContent)
                    HeroTag(stringResource(R.string.home_lkm_custom), tagBackground, tagContent)
                }
                Column {
                    Text(
                        text = stringResource(if (activated) R.string.home_working else R.string.home_shell_not_activated),
                        fontSize = 30.sp,
                        lineHeight = 36.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = versionName,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.onSurfaceVariantSummary,
                    )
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
    val logScrollState = rememberScrollState()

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
    LaunchedEffect(monitorEntries.size) {
        delay(60L)
        runCatching { logScrollState.animateScrollTo(logScrollState.maxValue) }
    }

    val logText = if (monitorEntries.isEmpty()) {
        buildString {
            appendLine("[monitor] 监控终端已就绪，始终驻留")
            appendLine(if (shellConnected) "[monitor] 正在持续监测权限请求与授权结果…" else "[monitor] 等待 Shell 会话（连接后自动开始监测）")
        }.trimEnd()
    } else {
        monitorEntries.asReversed().joinToString("\n") { entry ->
            val time = ShellMonitor.formatTime(entry.timestamp)
            val pkg = entry.packageName?.takeIf { it.isNotBlank() && !entry.message.contains(it) }?.let { " · $it" }.orEmpty()
            "$time [${entry.kind}] ${entry.message}$pkg"
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 18.dp, bottom = bottomInnerPadding + 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.home_status_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_debug_connection), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (shellConnected) "已连接 · ADB Shell（UID 2000）" else stringResource(R.string.home_disconnected),
                    color = if (shellConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    if (shellConnected) "已建立并验证真实 ADB Shell 会话，监控终端持续运行中。"
                    else "连接无线调试后会自动建立真实 Shell 会话并启动监控终端。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("监控终端", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (monitorRunning) "● 持续监测中 · 权限请求 / 包名 / 授予结果实时记录"
                            else "○ 已驻留 · 等待 Shell 会话",
                            color = if (monitorRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    TextButton(onClick = { ShellMonitor.clear() }) { Text("清空") }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 260.dp, max = 420.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLowest, RoundedCornerShape(14.dp))
                ) {
                    Text(
                        text = logText,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(logScrollState)
                            .padding(12.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface,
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