package com.sukisu.nova.ui.component

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.data.model.AppUpdateManifestParser
import com.sukisu.nova.data.repository.CiManagerUpdater
import com.sukisu.nova.data.repository.SettingsRepositoryImpl
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.util.module.LatestVersionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/** Fetches the manifest published by the token-less docs admin backend. */
object AppUpdateChecker {
    suspend fun check(betaChannel: Boolean): Result<LatestVersionInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = if (betaChannel) BETA_UPDATE_MANIFEST_URL else STABLE_UPDATE_MANIFEST_URL
            val request = Request.Builder()
                // Query timestamp bypasses the raw.githubusercontent.com CDN
                // cache so a freshly published update is visible immediately.
                .url("$baseUrl?t=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()
            ksuApp.okhttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                AppUpdateManifestParser.parse(response.body.string(), BuildConfig.APPLICATION_ID)
                    ?.takeIf { it.versionCode > BuildConfig.VERSION_CODE.toLong() }
            }
        }
    }
}

fun LatestVersionInfo.displayName(): String =
    title.ifBlank { "Saltfish Shell $versionName" }

/**
 * Bottom-sheet update prompt. The APK is downloaded and verified inside this
 * sheet (no browser jump); progress and install status stay on the current page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateBottomSheet(
    update: LatestVersionInfo,
    forceUpdate: Boolean,
    onDismiss: () -> Unit,
    onSkip: () -> Unit,
    onInstalledImmediately: () -> Unit = onDismiss,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isDownloading by remember(update.versionCode) { mutableStateOf(false) }
    var downloadedBytes by remember(update.versionCode) { mutableLongStateOf(0L) }
    var totalBytes by remember(update.versionCode) {
        mutableLongStateOf(update.sizeBytes.takeIf { it > 0L } ?: -1L)
    }
    var verifying by remember(update.versionCode) { mutableStateOf(false) }
    var installSubmitted by remember(update.versionCode) { mutableStateOf(false) }
    var error by remember(update.versionCode) { mutableStateOf<String?>(null) }
    var canInstallPackages by remember {
        mutableStateOf(Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls())
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canInstallPackages = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            context.packageManager.canRequestPackageInstalls()
    }

    val dismissEnabled = !forceUpdate && !isDownloading && !installSubmitted
    val currentDismissEnabled by rememberUpdatedState(dismissEnabled)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value -> value != SheetValue.Hidden || currentDismissEnabled },
    )
    val currentVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val newVersion = "${update.versionName} (${update.versionCode})"

    fun openInstallPermissionSettings() {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }
    }

    fun startDownload() {
        if (isDownloading) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            // Ask for "install unknown apps" before downloading the whole APK.
            openInstallPermissionSettings()
            return
        }
        isDownloading = true
        verifying = false
        installSubmitted = false
        downloadedBytes = 0L
        totalBytes = update.sizeBytes.takeIf { it > 0L } ?: -1L
        error = null
        scope.launch {
            try {
                val installedImmediately = withContext(Dispatchers.IO) {
                    val autoDelete = SettingsRepositoryImpl().autoDeleteUpdateApk
                    CiManagerUpdater(context).updateAndInstall(
                        update = update,
                        keepApk = !autoDelete,
                        onProgress = { done, total ->
                            scope.launch {
                                downloadedBytes = done
                                val effectiveTotal = when {
                                    total > 0L -> total
                                    update.sizeBytes > 0L -> update.sizeBytes
                                    else -> -1L
                                }
                                totalBytes = effectiveTotal
                                if (effectiveTotal > 0L && done >= effectiveTotal) verifying = true
                            }
                        },
                    )
                }
                if (installedImmediately) {
                    onInstalledImmediately()
                } else {
                    verifying = false
                    installSubmitted = true
                }
            } catch (e: Exception) {
                verifying = false
                error = e.message ?: context.getString(R.string.app_update_unknown_error)
            } finally {
                isDownloading = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 22.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.app_update_new_name_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = update.displayName(),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.app_update_current_version, currentVersion),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.app_update_new_version, newVersion),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                text = stringResource(R.string.app_update_changelog_label),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = update.changelog.ifBlank { stringResource(R.string.app_update_no_changelog) },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (forceUpdate) {
                Text(
                    text = stringResource(R.string.app_update_force_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (isDownloading) {
                val fraction = if (totalBytes > 0L) {
                    (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Text(
                    text = when {
                        verifying -> stringResource(R.string.app_update_verifying)
                        fraction != null -> stringResource(
                            R.string.app_update_downloading,
                            (fraction * 100f).toInt().coerceIn(0, 100),
                        )
                        else -> stringResource(R.string.app_update_downloading_unknown)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            installSubmitted.takeIf { it }?.let {
                Text(
                    text = stringResource(R.string.app_update_install_submitted),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            error?.let {
                Text(
                    text = stringResource(R.string.app_update_install_failed, it),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallPackages && !installSubmitted) {
                OutlinedButton(
                    onClick = ::openInstallPermissionSettings,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(stringResource(R.string.app_update_allow_installs))
                }
            }

            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (installSubmitted) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(stringResource(R.string.app_update_done))
                    }
                } else {
                    if (!forceUpdate) {
                        TextButton(
                            onClick = onSkip,
                            enabled = !isDownloading,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Text(stringResource(R.string.app_update_skip))
                        }
                    }
                    Button(
                        onClick = ::startDownload,
                        enabled = !isDownloading,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(
                            when {
                                isDownloading && verifying -> stringResource(R.string.app_update_verifying)
                                isDownloading -> {
                                    val fraction = if (totalBytes > 0L) {
                                        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else null
                                    if (fraction != null) {
                                        stringResource(R.string.app_update_downloading, (fraction * 100f).toInt().coerceIn(0, 100))
                                    } else {
                                        stringResource(R.string.app_update_installing)
                                    }
                                }
                                error != null -> stringResource(R.string.app_update_retry)
                                else -> stringResource(R.string.app_update_download)
                            },
                        )
                    }
                }
            }
        }
    }
}