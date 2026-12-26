package com.sukisu.nova.ui.component

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.data.repository.AppUpdateChannelPreference
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.theme.Shapes
import com.sukisu.nova.ui.theme.ThemeController
import com.sukisu.nova.ui.theme.Typography
import com.sukisu.nova.ui.theme.animateAsState
import com.sukisu.nova.ui.theme.rememberKernelSUColorScheme
import com.sukisu.nova.ui.util.module.LatestVersionInfo

internal const val STABLE_UPDATE_MANIFEST_URL =
    "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-update.json"
internal const val BETA_UPDATE_MANIFEST_URL =
    "https://raw.githubusercontent.com/zoop0/Saltfish-Shell/master/docs/app-update-beta.json"

@Composable
fun AppUpdateGate(enabled: Boolean) {
    val context = LocalContext.current
    val uiMode = LocalUiMode.current
    var update by remember { mutableStateOf<LatestVersionInfo?>(null) }
    var updateIsBeta by remember { mutableStateOf(false) }
    var hasCompletedInitialCheck by remember { mutableStateOf(false) }
    var refreshCounter by remember { mutableStateOf(0) }
    var skippedVersionCode by remember { mutableStateOf(0L) }
    var handledManualRequestId by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { AppUpdateChannelPreference.load(context) }
    val betaChannel = AppUpdateChannelPreference.betaEnabled
    val manualRequestId = AppUpdateRequest.requestId
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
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
        val result = AppUpdateChecker.check(betaChannel)
        // A temporary network failure must not dismiss a forced-update gate
        // that was already shown. A successfully fetched disabled/invalid manifest may clear it.
        if (result.isSuccess) {
            val candidate = result.getOrNull()
            // Every cold start (and every return to foreground) re-reads the
            // backend manifest and immediately shows a newly published release.
            // "Skip" only suppresses that version for the current process so a
            // later cold start can still detect a newly posted update.
            val effectiveForce = candidate != null && !betaChannel && candidate.forceUpdate
            if (candidate != null) updateIsBeta = betaChannel
            update = candidate?.takeIf {
                effectiveForce || manualCheck || it.versionCode != skippedVersionCode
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
    val sheet: @Composable () -> Unit = {
        AppUpdateBottomSheet(
            update = currentUpdate,
            forceUpdate = currentUpdate.forceUpdate,
            isBeta = updateIsBeta,
            onDismiss = {
                if (updateIsBeta || !currentUpdate.forceUpdate) skippedVersionCode = currentUpdate.versionCode
                update = null
            },
            onSkip = {
                skippedVersionCode = currentUpdate.versionCode
                update = null
            },
        )
    }

    if (uiMode == UiMode.Miuix) {
        AppUpdateMaterialTheme(sheet)
    } else {
        sheet()
    }
}

@Composable
private fun AppUpdateMaterialTheme(content: @Composable () -> Unit) {
    val appSettings = remember { ThemeController.getAppSettings() }
    val colorMode = appSettings.colorMode
    val darkTheme = colorMode.isDark || (colorMode.isSystem && isSystemInDarkTheme())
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