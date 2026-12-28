package com.sukisu.nova.ui.component

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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

/** Persists the version the user chose to skip so theme changes/restarts never nag again. */
internal object AppUpdateSkipStore {
    private const val PREFS = "saltfish_update_skip"
    private const val KEY_VERSION_CODE = "skipped_version_code"

    fun skippedVersion(context: android.content.Context): Long =
        context.getSharedPreferences(PREFS, 0).getLong(KEY_VERSION_CODE, 0L)

    fun markSkipped(context: android.content.Context, versionCode: Long) {
        context.getSharedPreferences(PREFS, 0).edit()
            .putLong(KEY_VERSION_CODE, versionCode)
            .apply()
    }
}

@Composable
fun AppUpdateGate(enabled: Boolean) {
    val context = LocalContext.current
    val uiMode = LocalUiMode.current
    val startupState by AppStartupPrefetch.state.collectAsState()
    var update by remember { mutableStateOf<LatestVersionInfo?>(null) }
    var updateIsBeta by remember { mutableStateOf(false) }
    var skippedVersionCode by remember { mutableLongStateOf(AppUpdateSkipStore.skippedVersion(context)) }
    var handledManualRequestId by remember { mutableIntStateOf(0) }
    var resumeCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        AppUpdateChannelPreference.load(context)
        AppStartupPrefetch.start(context)
    }
    val betaChannel = AppUpdateChannelPreference.betaEnabled
    val manualRequestId = AppUpdateRequest.requestId

    // Warm-up is launched in MainActivity.onCreate together with the splash;
    // gates only consume its StateFlow. Returning to foreground silently
    // refreshes the manifests without blocking anything.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumeCount += 1
        if (resumeCount > 1) AppStartupPrefetch.refreshUpdates(context)
    }

    val channelReady = if (betaChannel) startupState.betaReady else startupState.stableReady
    // Only the single newest build of the selected channel may prompt. Older
    // cached candidates (or a manifest that still points at the installed
    // build) are ignored so updating once never triggers a second prompt.
    val channelCandidate = (if (betaChannel) startupState.betaCandidate else startupState.stableCandidate)
        ?.takeIf { it.versionCode > BuildConfig.VERSION_CODE.toLong() }

    LaunchedEffect(enabled, channelReady, channelCandidate?.versionCode, channelCandidate?.forceUpdate, betaChannel) {
        if (!enabled || BuildConfig.IS_PR_BUILD || !channelReady) return@LaunchedEffect
        val candidate = channelCandidate
        if (candidate == null) {
            update = null
            return@LaunchedEffect
        }
        val effectiveForce = !betaChannel && candidate.forceUpdate
        if (effectiveForce || candidate.versionCode != skippedVersionCode) {
            updateIsBeta = betaChannel
            update = candidate
        }
    }

    LaunchedEffect(manualRequestId) {
        if (manualRequestId <= handledManualRequestId) return@LaunchedEffect
        handledManualRequestId = manualRequestId
        if (BuildConfig.IS_PR_BUILD) {
            AppUpdateRequest.reportResult(AppUpdateRequest.Status.Unsupported)
            return@LaunchedEffect
        }
        val result = AppUpdateChecker.check(betaChannel)
        if (result.isSuccess) {
            val candidate = result.getOrNull()
            if (candidate != null) {
                updateIsBeta = betaChannel
                update = candidate
            }
            AppUpdateRequest.reportResult(
                if (candidate == null) AppUpdateRequest.Status.NoUpdate
                else AppUpdateRequest.Status.Available(candidate.versionName)
            )
        } else {
            AppUpdateRequest.reportResult(
                AppUpdateRequest.Status.Failed(
                    result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "network error"
                )
            )
        }
    }

    val currentUpdate = update?.takeIf { it.versionCode > BuildConfig.VERSION_CODE.toLong() } ?: return
    val sheet: @Composable () -> Unit = {
        AppUpdateBottomSheet(
            update = currentUpdate,
            forceUpdate = currentUpdate.forceUpdate,
            isBeta = updateIsBeta,
            onDismiss = {
                if (updateIsBeta || !currentUpdate.forceUpdate) {
                    skippedVersionCode = currentUpdate.versionCode
                    AppUpdateSkipStore.markSkipped(context, currentUpdate.versionCode)
                }
                update = null
            },
            onSkip = {
                skippedVersionCode = currentUpdate.versionCode
                AppUpdateSkipStore.markSkipped(context, currentUpdate.versionCode)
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