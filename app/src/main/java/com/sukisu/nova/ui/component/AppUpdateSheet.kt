package com.sukisu.nova.ui.component

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

/** Fetches the manifest published by the token-less docs admin backend. */
object AppUpdateChecker {
    suspend fun check(betaChannel: Boolean): Result<LatestVersionInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val path = if (betaChannel) "docs/app-update-beta.json" else "docs/app-update.json"
            val rawUrl = if (betaChannel) BETA_UPDATE_MANIFEST_URL else STABLE_UPDATE_MANIFEST_URL
            val raw = com.sukisu.nova.data.repository.RemoteManifestClient.fetchText(
                ksuApp.okhttpClient,
                path,
                rawUrl,
            )
            AppUpdateManifestParser.parse(raw, BuildConfig.APPLICATION_ID)
                ?.takeIf { it.versionCode > BuildConfig.VERSION_CODE.toLong() }
        }
    }
}

fun LatestVersionInfo.displayName(): String =
    title.ifBlank { "Saltfish Shell $versionName" }

/**
 * Board-style update popup. Stable and beta channels share the same cards but
 * use different labels; beta updates are never forced and both optional
 * channels show "跳过" beside "下载". The download progress and install
 * hand-off stay inside this dialog.
 */
@Composable
fun AppUpdateBottomSheet(
    update: LatestVersionInfo,
    forceUpdate: Boolean,
    isBeta: Boolean = false,
    onDismiss: () -> Unit,
    onSkip: () -> Unit,
    onInstalledImmediately: () -> Unit = onDismiss,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val effectiveForce = forceUpdate && !isBeta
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

    val dismissEnabled = !effectiveForce && !isDownloading && !installSubmitted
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

    val progressFraction = if (totalBytes > 0L) {
        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
    } else null

    Dialog(
        onDismissRequest = { if (dismissEnabled) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = dismissEnabled,
            dismissOnClickOutside = dismissEnabled,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            // Truly centered floating card: real full-screen centering box and
            // a bounded height so a long changelog scrolls inside the card
            // instead of stretching from the top to the bottom of the screen.
            val cardMaxHeight = (maxHeight * 0.78f).coerceAtMost(560.dp)
            Surface(
                modifier = Modifier.fillMaxWidth().widthIn(max = 420.dp).heightIn(max = cardMaxHeight),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                tonalElevation = 4.dp,
                shadowElevation = 18.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    /* ── 板块 1：标题 + 版本对照 ─────────────────────── */
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (isBeta) R.string.app_update_sheet_beta_title
                                        else R.string.app_update_sheet_title,
                                    ),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (effectiveForce) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.app_update_force_badge),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                VersionTile(
                                    label = stringResource(R.string.app_update_current_label),
                                    value = currentVersion,
                                    emphasized = false,
                                    modifier = Modifier.weight(1f),
                                )
                                VersionTile(
                                    label = stringResource(
                                        if (isBeta) R.string.app_update_beta_version_label_short
                                        else R.string.app_update_target_label,
                                    ),
                                    value = newVersion,
                                    emphasized = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    /* ── 板块 2：更新公告 / 测试版更新内容 ──────────── */
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (isBeta) R.string.app_update_beta_changelog_label
                                    else R.string.app_update_changelog_label,
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = update.changelog.ifBlank { stringResource(R.string.app_update_no_changelog) },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 14,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = update.displayName(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    /* ── 下载进度 / 状态 ─────────────────────────────── */
                    if (isDownloading || installSubmitted || error != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (isDownloading) {
                                    if (progressFraction != null) {
                                        LinearProgressIndicator(
                                            progress = { progressFraction },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                    Text(
                                        text = when {
                                            verifying -> stringResource(R.string.app_update_verifying)
                                            progressFraction != null -> stringResource(
                                                R.string.app_update_downloading,
                                                (progressFraction * 100f).toInt().coerceIn(0, 100),
                                            )
                                            else -> stringResource(R.string.app_update_downloading_unknown)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                                if (installSubmitted) {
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
                            }
                        }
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
                    if (installSubmitted) {
                        Button(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Text(stringResource(R.string.app_update_done))
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!effectiveForce) {
                                OutlinedButton(
                                    onClick = onSkip,
                                    enabled = !isDownloading,
                                    modifier = Modifier.weight(1f).height(50.dp),
                                    shape = RoundedCornerShape(16.dp),
                                ) {
                                    Text(stringResource(R.string.app_update_skip))
                                }
                            }
                            Button(
                                onClick = ::startDownload,
                                enabled = !isDownloading,
                                modifier = Modifier.weight(1f).height(50.dp),
                                shape = RoundedCornerShape(16.dp),
                            ) {
                                Text(
                                    when {
                                        isDownloading && verifying -> stringResource(R.string.app_update_verifying)
                                        isDownloading -> {
                                            if (progressFraction != null) {
                                                stringResource(
                                                    R.string.app_update_downloading,
                                                    (progressFraction * 100f).toInt().coerceIn(0, 100),
                                                )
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
    }
}

@Composable
private fun VersionTile(
    label: String,
    value: String,
    emphasized: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = if (emphasized) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.46f)
        },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (emphasized) FontWeight.Bold else FontWeight.Medium,
                color = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
