package com.sukisu.nova.ui.screen.home

import android.os.Build
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.ui.text.style.TextOverflow
import com.sukisu.nova.ui.component.AppIconImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellMonitorEventBus
import com.sukisu.nova.adb.ShellRuntimeTracker
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.LocalMainPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.sukisu.nova.ui.navigation3.Route
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sukisu.nova.ui.viewmodel.HomeViewModel
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.LocalCustomTexts
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.R
import android.os.SystemClock
import android.provider.Settings
import kotlinx.coroutines.delay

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
    val defaultAppName = stringResource(R.string.app_name)
    // Some imported themes still carry the upstream SukiSU Nova / 杂鱼面具 branding.
    // Do not let those names replace Saltfish Shell; unrelated creator-defined names remain intact.
    fun isUpstreamManagerName(value: String): Boolean {
        val normalized = value.lowercase().replace(Regex("[\\s_-]+"), "")
        return "杂鱼面具" in value || "sukisunova" in normalized
    }
    val requestedThemeName = localizedThemeAppName.ifBlank {
        if (languageTag.startsWith("zh", ignoreCase = true)) {
            defaultAppName
        } else {
            genericThemeHomeTitle.ifBlank { defaultAppName }
        }
    }
    val containsUpstreamBranding = isUpstreamManagerName(localizedThemeAppName) || isUpstreamManagerName(genericThemeHomeTitle)
    val themeAppName = if (containsUpstreamBranding) defaultAppName else requestedThemeName
    val homeViewModel = viewModel<HomeViewModel>()
    var shellSessionConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    var wasCurrentPage by remember { mutableStateOf(isCurrentPage) }
    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage && !wasCurrentPage) homeViewModel.refresh()
        wasCurrentPage = isCurrentPage
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellSessionConnected = AdbSessionManager.isConnected()
        homeViewModel.onResume(isCurrentPage)
    }
    val shellAppPermissionPrefs = remember { context.getSharedPreferences("saltfish_shell_app_permissions", 0) }
    var authorizedShellAppCount by remember {
        mutableIntStateOf(shellAppPermissionPrefs.getStringSet("allowed_packages", emptySet()).orEmpty().size)
    }
    DisposableEffect(shellAppPermissionPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key == "allowed_packages") {
                authorizedShellAppCount = prefs.getStringSet("allowed_packages", emptySet()).orEmpty().size
            }
        }
        shellAppPermissionPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { shellAppPermissionPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val activationPrefs = remember { context.getSharedPreferences("saltfish_activation", 0) }
    var activationEnabled by remember { mutableStateOf(activationPrefs.getBoolean("activated", false)) }
    var activationBackend by remember { mutableStateOf(activationPrefs.getString("backend", "").orEmpty()) }
    DisposableEffect(activationPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == null || key == "activated" || key == "backend") {
                shellSessionConnected = AdbSessionManager.isConnected()
            }
            if (key == null || key == "activated") {
                activationEnabled = prefs.getBoolean("activated", false)
            }
            if (key == null || key == "backend") {
                activationBackend = prefs.getString("backend", "").orEmpty()
            }
        }
        activationPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { activationPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val activationValid = activationEnabled &&
        activationBackend == "adb_shell" &&
        shellSessionConnected
    var runtimeElapsedMs by remember { mutableLongStateOf(ShellRuntimeTracker.elapsedMillis(context)) }
    LaunchedEffect(activationValid) {
        while (true) {
            shellSessionConnected = AdbSessionManager.isConnected()
            if (!shellSessionConnected) ShellRuntimeTracker.stop(context)
            runtimeElapsedMs = ShellRuntimeTracker.elapsedMillis(context)
            delay(1_000)
        }
    }
    val runtimeText = if (!activationValid) "未启动" else {
        val totalSeconds = runtimeElapsedMs / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        String.format(java.util.Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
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

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Icon(
                            Icons.Rounded.PowerSettingsNew,
                            contentDescription = null,
                            modifier = Modifier.padding(11.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(themeAppName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(if (activationValid) "工作中" else "未连接", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        Text("版本 $versionName", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                        if (activationValid) {
                            Text("ADB Shell · UID 2000", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text(
                    stringResource(R.string.home_shell_description),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(onClick = { navigator.push(Route.Activation) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Wifi, contentDescription = null)
                    Text("  "+stringResource(R.string.home_start_activation))
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(20.dp),
                onClick = { scope.launch { mainPagerState.animateToPage(1) } },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text("已授权软件", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "$authorizedShellAppCount 个应用",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            Card(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.home_runtime), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(runtimeText, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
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
            onClick = { navigator.push(Route.About) },
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("贡献", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("查看上游贡献者及参考项目", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    Text(stringResource(R.string.donation_entry_summary), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
    }
}

private data class ShellPermissionApp(
    val applicationInfo: ApplicationInfo,
    val label: String,
    val packageName: String,
    val firstInstallTime: Long,
    val isSystem: Boolean,
)

@Composable
fun ShellPermissionsPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val packageManager = context.packageManager
    val preferences = remember { context.getSharedPreferences("saltfish_shell_app_permissions", 0) }
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    var apps by remember { mutableStateOf<List<ShellPermissionApp>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showSystemApps by remember { mutableStateOf(false) }
    var sortByInstallTime by remember { mutableStateOf(true) }
    var showSortMenu by remember { mutableStateOf(false) }
    var grantedPackages by remember { mutableStateOf(preferences.getStringSet("allowed_packages", emptySet()).orEmpty().toSet()) }

    suspend fun loadApps() {
        val loadedApps = withContext(Dispatchers.IO) {
            runCatching {
                packageManager.getInstalledApplications(PackageManager.GET_META_DATA).map { app ->
                    ShellPermissionApp(
                        applicationInfo = app,
                        label = packageManager.getApplicationLabel(app).toString(),
                        packageName = app.packageName,
                        firstInstallTime = runCatching { packageManager.getPackageInfo(app.packageName, 0).firstInstallTime }.getOrDefault(0L),
                        isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    )
                }
            }.getOrDefault(emptyList())
        }
        apps = loadedApps
        val installedPackages = loadedApps.mapTo(mutableSetOf()) { it.packageName }
        val savedPackages = preferences.getStringSet("allowed_packages", emptySet()).orEmpty()
        val validPackages = savedPackages.intersect(installedPackages).toMutableSet()
        if (validPackages != savedPackages) {
            preferences.edit().putStringSet("allowed_packages", validPackages).apply()
        }
        grantedPackages = validPackages
    }

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) {
            shellConnected = AdbSessionManager.isConnected()
            loadApps()
            grantedPackages = preferences.getStringSet("allowed_packages", emptySet()).orEmpty().toSet()
            while (isCurrentPage) {
                shellConnected = AdbSessionManager.isConnected()
                delay(1_000)
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shellConnected = AdbSessionManager.isConnected()
    }

    val visibleApps = remember(apps, search, selectedTab, showSystemApps, sortByInstallTime, grantedPackages) {
        apps.asSequence()
            .filter { showSystemApps || !it.isSystem }
            .filter { search.isBlank() || it.label.contains(search, true) || it.packageName.contains(search, true) }
            .filter { selectedTab == 0 || it.packageName in grantedPackages }
            .let { sequence -> if (sortByInstallTime) sequence.sortedByDescending { it.firstInstallTime } else sequence.sortedBy { it.label.lowercase() } }
            .toList()
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)
            .padding(top = 10.dp, bottom = bottomInnerPadding + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(
                onClick = { navigator.push(Route.ShellMonitor) },
                enabled = shellConnected,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Article, contentDescription = "Shell监听日志")
            }
            Text("Shell权限", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { showSystemApps = !showSystemApps }) {
                    Icon(Icons.Rounded.Apps, contentDescription = "显示系统应用", tint = if (showSystemApps) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(onClick = { showSortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序") }
                    DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                        DropdownMenuItem(text = { Text("安装时间") }, onClick = { sortByInstallTime = true; showSortMenu = false }, trailingIcon = { if (sortByInstallTime) Text("✓") })
                        DropdownMenuItem(text = { Text("名称") }, onClick = { sortByInstallTime = false; showSortMenu = false }, trailingIcon = { if (!sortByInstallTime) Text("✓") })
                    }
                }
            }
        }
        OutlinedTextField(
            value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(),
            singleLine = true, shape = RoundedCornerShape(18.dp),
            placeholder = { Text("搜索应用名称或包名") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = selectedTab == 0, onClick = { selectedTab = 0 }, label = { Text("全部 (${apps.size})") })
            FilterChip(selected = selectedTab == 1, onClick = { selectedTab = 1 }, label = { Text("已授权 Shell 权限 (${grantedPackages.size})") })
        }
        if (!shellConnected) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text("尚未建立 ADB Shell 连接。请先完成激活；当前开关仅保存应用授权名单，连接成功后由 Shell 服务校验。", Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
            }
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(visibleApps, key = { it.packageName }) { app ->
                val allowed = app.packageName in grantedPackages
                Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        AppIconImage(Modifier.size(46.dp), app.applicationInfo, app.label)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(app.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (allowed) "始终允许" else "拒绝", style = MaterialTheme.typography.labelSmall, color = if (allowed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = allowed, enabled = shellConnected, onCheckedChange = { checked ->
                            val updated = grantedPackages.toMutableSet().apply { if (checked) add(app.packageName) else remove(app.packageName) }
                            grantedPackages = updated
                            preferences.edit().putStringSet("allowed_packages", updated).apply()
                            ShellMonitorEventBus.publish(
                                "应用授权",
                                "${app.label}（${app.packageName}）${if (checked) "已设为始终允许" else "已设为拒绝"}",
                            )
                        })
                    }
                }
            }
            if (visibleApps.isEmpty()) item {
                Text(if (selectedTab == 1) "暂无已授权应用" else "没有找到匹配的应用", Modifier.fillMaxWidth().padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun StatusPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    var shellConnected by remember { mutableStateOf(AdbSessionManager.isConnected()) }
    LaunchedEffect(isCurrentPage) {
        while (isCurrentPage) {
            shellConnected = AdbSessionManager.isConnected()
            delay(1_000)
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
                )
                Text(
                    stringResource(R.string.home_status_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Card(
            onClick = { navigator.push(Route.ShellMonitor) },
            enabled = shellConnected,
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("实时监控终端", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(if (shellConnected) "只读实时日志 · 权限变化与脚本输出" else "需要先完成 Shell 激活",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("仅接收日志，不提供命令输入。", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(
            onClick = { navigator.push(Route.InteractiveTerminal) },
            enabled = shellConnected,
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("安卓调试终端", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(if (shellConnected) "持久 Shell 会话 · 保留目录与环境变量" else "需要先完成 Shell 激活",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("支持手动命令、实时输出和历史命令。", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        Card(
            onClick = { navigator.push(Route.Terminal) },
            enabled = shellConnected,
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("ADB 指令终端", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(if (shellConnected) "单条或批量执行指令，完成后返回退出码。" else "需要先完成 Shell 激活",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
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
