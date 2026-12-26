package com.sukisu.nova.ui.component

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.data.model.AppUpdateManifestParser
import com.sukisu.nova.data.repository.AppUpdateChannelPreference
import com.sukisu.nova.data.repository.CiManagerUpdater
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.theme.Shapes
import com.sukisu.nova.ui.theme.ThemeController
import com.sukisu.nova.ui.theme.Typography
import com.sukisu.nova.ui.theme.animateAsState
import com.sukisu.nova.ui.theme.rememberKernelSUColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

internal const val STABLE_UPDATE_MANIFEST_URL =
    "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-update.json"
internal const val BETA_UPDATE_MANIFEST_URL =
    "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-update-beta.json"

@Composable
fun AppUpdateGate(enabled: Boolean) {
    val context = LocalContext.current
    val uiMode = LocalUiMode.current
    val scope = rememberCoroutineScope()
    var update by remember { mutableStateOf<com.sukisu.nova.ui.util.module.LatestVersionInfo?>(null) }
    var isInstalling by remember { mutableStateOf(false) }
    var installSubmitted by remember { mutableStateOf(false) }
    var installError by remember { mutableStateOf<String?>(null) }
    var canInstallPackages by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls())
    }
    var hasCompletedInitialCheck by remember { mutableStateOf(false) }
    var refreshCounter by remember { mutableStateOf(0) }
    var skippedVersionCode by remember { mutableStateOf(0L) }
    var handledManualRequestId by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { AppUpdateChannelPreference.load(context) }
    val betaChannel = AppUpdateChannelPreference.betaEnabled
    val manualRequestId = AppUpdateRequest.requestId
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canInstallPackages = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
        if (hasCompletedInitialCheck) refreshCounter += 1
    }

    LaunchedEffect(enabled, refreshCounter, betaChannel, manualRequestId) {
        val manualCheck = manualRequestId > handledManualRequestId
        if ((!enabled && !manualCheck) || BuildConfig.IS_PR_BUILD) {
            if (manualCheck) {
                handledManualRequestId = manualRequestId
                AppUpdateRequest.reportResult(AppUpdateRequest.Status.Unsupported)
            }
            return@LaunchedEffect
        }
        if (manualCheck) handledManualRequestId = manualRequestId
        val settings = SettingsRepositoryImpl()
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(if (betaChannel) BETA_UPDATE_MANIFEST_URL else STABLE_UPDATE_MANIFEST_URL)
                    .header("Cache-Control", "no-cache")
                    .build()
                ksuApp.okhttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("HTTP ${response.code}")
                    val raw = response.body.string()
                    AppUpdateManifestParser.parse(raw, BuildConfig.APPLICATION_ID)
                }
            }
        }
        // A temporary network failure must not dismiss a forced-update gate
        // that was already shown. A successfully fetched disabled/invalid manifest may clear it.
        if (result.isSuccess) {
            val candidate = result.getOrNull()?.takeIf {
                it.versionCode > BuildConfig.VERSION_CODE.toLong()
            }
            update = candidate?.takeIf {
                it.forceUpdate ||
                    ((settings.checkUpdate || manualCheck) && (manualCheck || it.versionCode != skippedVersionCode))
            }
            if (manualCheck) {
                AppUpdateRequest.reportResult(
                    if (candidate == null) AppUpdateRequest.Status.NoUpdate
                    else AppUpdateRequest.Status.Available(candidate.versionName)
                )
            }
        } else if (manualCheck) {
            AppUpdateRequest.reportResult(
                AppUpdateRequest.Status.Failed(
                    result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "network error"
                )
            )
        }
        hasCompletedInitialCheck = true
    }

    val currentUpdate = update ?: return
    val showInstallPermissionAction = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallPackages

    val dialog: @Composable () -> Unit = {
        AlertDialog(
            onDismissRequest = {
                if (!currentUpdate.forceUpdate && !isInstalling) update = null
            },
            properties = DialogProperties(
                dismissOnBackPress = !currentUpdate.forceUpdate && !isInstalling,
                dismissOnClickOutside = !currentUpdate.forceUpdate && !isInstalling,
            ),
            title = { Text(stringResource(R.string.app_update_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.app_update_version, currentUpdate.versionName))
                    if (currentUpdate.changelog.isNotBlank()) {
                        Text(currentUpdate.changelog, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        stringResource(
                            if (currentUpdate.forceUpdate) R.string.app_update_force_notice
                            else R.string.app_update_optional_notice
                        ),
                        color = if (currentUpdate.forceUpdate) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (installSubmitted) {
                        Text(
                            stringResource(R.string.app_update_install_submitted),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    installError?.let {
                        Text(
                            stringResource(R.string.app_update_install_failed, it),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isInstalling,
                    onClick = {
                        scope.launch {
                            isInstalling = true
                            installError = null
                            try {
                                installSubmitted = false
                                val installedImmediately = withContext(Dispatchers.IO) {
                                    val settings = SettingsRepositoryImpl()
                                    CiManagerUpdater(context).updateAndInstall(
                                        currentUpdate,
                                        keepApk = !settings.autoDeleteUpdateApk,
                                    )
                                }
                                if (installedImmediately) {
                                    update = null
                                } else {
                                    installSubmitted = true
                                }
                            } catch (error: Exception) {
                                installError = error.message ?: context.getString(R.string.app_update_unknown_error)
                            } finally {
                                isInstalling = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(if (isInstalling) R.string.app_update_installing else R.string.app_update_now))
                }
            },
            dismissButton = {
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    if (showInstallPermissionAction) {
                        TextButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                            Uri.parse("package:${context.packageName}"),
                                        ),
                                    )
                                }
                            },
                        ) {
                            Text(stringResource(R.string.app_update_allow_installs))
                        }
                    }
                    if (!currentUpdate.forceUpdate) {
                        TextButton(
                            enabled = !isInstalling,
                            onClick = {
                                skippedVersionCode = currentUpdate.versionCode
                                update = null
                            },
                        ) {
                            Text(stringResource(R.string.app_update_skip))
                        }
                    }
                }
            },
        )
    }

    if (uiMode == UiMode.Miuix) {
        AppUpdateMaterialTheme(dialog)
    } else {
        dialog()
    }
}

@Composable
private fun AppUpdateMaterialTheme(content: @Composable () -> Unit) {
    val appSettings = remember { ThemeController.getAppSettings() }
    val colorMode = appSettings.colorMode
    val darkTheme = colorMode.isDark || (colorMode.isSystem && androidx.compose.foundation.isSystemInDarkTheme())
    val seedColor = when {
        appSettings.keyColor != 0 -> Color(appSettings.keyColor)
        colorMode.isMonet -> Color.Unspecified
        else -> Color(0xFF3482FF)
    }
    val colorScheme = rememberKernelSUColorScheme(
        seedColor = seedColor,
        isDark = darkTheme,
        isAmoled = colorMode.isAmoled,
        paletteStyle = appSettings.paletteStyle,
        colorSpec = appSettings.colorSpec,
    )
    MaterialExpressiveTheme(
        colorScheme = colorScheme.animateAsState(),
        motionScheme = MotionScheme.expressive(),
        shapes = Shapes,
        typography = Typography,
        content = content,
    )
}
