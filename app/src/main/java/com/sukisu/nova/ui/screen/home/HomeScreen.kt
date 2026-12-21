package com.sukisu.nova.ui.screen.home

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.Terminal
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
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.LocalMainPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.sukisu.nova.ui.navigation3.Route
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.ui.viewmodel.HomeViewModel
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.LocalCustomTexts
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.AdbPairingService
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
    val themeAppName = localizedThemeAppName.ifBlank {
        if (languageTag.startsWith("zh", ignoreCase = true)) {
            stringResource(R.string.app_name)
        } else {
            genericThemeHomeTitle.ifBlank { stringResource(R.string.app_name) }
        }
    }
    val homeViewModel = viewModel<HomeViewModel>()
    var wasCurrentPage by remember { mutableStateOf(isCurrentPage) }
    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage && !wasCurrentPage) homeViewModel.refresh()
        wasCurrentPage = isCurrentPage
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        homeViewModel.onResume(isCurrentPage)
    }
    val homeLoadState by homeViewModel.uiState.collectAsState()
    val authorizedCount = homeLoadState.content?.superuserCount ?: 0
    val appUpdateInfo = homeLoadState.content?.appUpdateInfo
    val appUpdateBusy = homeLoadState.content?.appUpdateBusy == true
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
                        Text(stringResource(R.string.home_shell_service), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text(if (activationValid) stringResource(R.string.home_shell_activated) else stringResource(R.string.home_shell_not_activated), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        if (activationValid) {
                            Text(
                                when (activationBackend) {
                                    "adb_shell" -> stringResource(R.string.home_backend_adb)
                                    "root" -> stringResource(R.string.home_backend_root)
                                    else -> ""
                                },
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelSmall,
                            )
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
                enabled = authorizedCount > 0,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.home_authorized_apps), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(authorizedCount?.toString() ?: stringResource(R.string.home_unavailable), style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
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

        if (appUpdateInfo != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(R.string.app_update_available, appUpdateInfo.versionName),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (appUpdateInfo.changelog.isNotBlank()) {
                        Text(
                            appUpdateInfo.changelog,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { homeViewModel.installAppUpdate() },
                        enabled = !appUpdateBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            stringResource(
                                if (appUpdateBusy) R.string.app_update_downloading
                                else R.string.app_update_install_button,
                            ),
                        )
                    }
                }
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

@Composable
fun ShellPermissionsPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var shellUid by remember { mutableStateOf<Int?>(null) }
    var checking by remember { mutableStateOf(false) }
    var verificationFailed by remember { mutableStateOf(false) }

    fun verifyShellSession() {
        if (checking) return
        checking = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    check(AdbSessionManager.isConnected()) { "ADB Shell session is disconnected" }
                    val uid = AdbSessionManager.execute("id -u").trim().toIntOrNull()
                        ?: error("ADB Shell returned an invalid UID")
                    check(uid == 2000) { "Unexpected Shell UID: $uid" }
                    uid
                }
            }
            shellUid = result.getOrNull()
            verificationFailed = result.isFailure
            checking = false
        }
    }

    LaunchedEffect(isCurrentPage) {
        if (isCurrentPage) verifyShellSession()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (isCurrentPage) verifyShellSession()
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 18.dp, bottom = bottomInnerPadding + 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.home_shell_permissions),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = if (shellUid == 2000) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(
                            stringResource(
                                when {
                                    checking -> R.string.home_shell_verifying
                                    shellUid == 2000 -> R.string.home_shell_session_active
                                    verificationFailed -> R.string.home_shell_verify_failed
                                    else -> R.string.home_shell_session_missing
                                },
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (shellUid == 2000) {
                            Text(
                                stringResource(R.string.home_shell_uid, shellUid!!),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.home_shell_permission_rule),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (shellUid == 2000) {
                    OutlinedButton(
                        onClick = {
                            context.startService(AdbPairingService.disconnectIntent(context))
                            AdbSessionManager.close()
                            shellUid = null
                            verificationFailed = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.home_shell_disconnect))
                    }
                } else {
                    Button(
                        onClick = { navigator.push(Route.Activation) },
                        enabled = !checking,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.home_go_activate))
                    }
                }
                OutlinedButton(
                    onClick = { verifyShellSession() },
                    enabled = !checking,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.home_shell_refresh_status))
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
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(top = 18.dp, bottom = bottomInnerPadding + 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.home_status_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_debug_connection), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.home_disconnected), color = MaterialTheme.colorScheme.error)
                Text(
                    stringResource(R.string.home_status_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Card(shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.home_terminal), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.home_activate_first), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.home_terminal_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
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
