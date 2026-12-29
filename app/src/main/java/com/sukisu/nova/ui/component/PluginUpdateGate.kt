package com.sukisu.nova.ui.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.adbplugin.AdbPluginManager
import com.sukisu.nova.adbplugin.PluginUpdateChecker
import com.sukisu.nova.adbplugin.RemotePluginInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Independent plugin update prompt. It never waits for a new main app build:
 * the remote plugin manifest is compared directly with the installed plugin.
 */
private object PluginUpdateSkipStore {
    private const val PREFS = "saltfish_plugin_update_skip"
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
fun PluginUpdateGate(enabled: Boolean) {
    if (!enabled || BuildConfig.IS_PR_BUILD) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var remote by remember { mutableStateOf<RemotePluginInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var skipped by remember { mutableStateOf(PluginUpdateSkipStore.skippedVersion(context)) }

    LaunchedEffect(Unit) {
        delay(1800)
        val result = PluginUpdateChecker.check().getOrNull() ?: return@LaunchedEffect
        // A missing plugin is installed through the activation flow; only prompt
        // when the user already has an older plugin installed.
        if (!AdbPluginManager.isInstalled()) return@LaunchedEffect
        if (result.versionCode <= AdbPluginManager.installedVersionCode()) return@LaunchedEffect
        if (result.minAppVersionCode > BuildConfig.VERSION_CODE.toLong()) return@LaunchedEffect
        if (result.versionCode == skipped) return@LaunchedEffect
        remote = result
    }

    val update = remote ?: return
    AlertDialog(
        onDismissRequest = { if (!downloading) { skipped = update.versionCode; PluginUpdateSkipStore.markSkipped(context, update.versionCode); remote = null } },
        title = { Text(stringResourcePluginUpdate(update)) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                Text(
                    "已安装：${AdbPluginManager.installedVersionName()} → 最新：${update.versionName}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                update.changelog.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (downloading) Text("正在下载并校验插件…", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (!downloading) {
                TextButton(onClick = {
                    downloading = true
                    error = null
                    scope.launch {
                        val result = AdbPluginManager.downloadAndInstallPlugin(update)
                        downloading = false
                        result.onSuccess { remote = null }
                            .onFailure { error = it.message ?: "插件更新失败" }
                    }
                }) { Text("下载并安装") }
            }
        },
        dismissButton = {
            if (!downloading) {
                TextButton(onClick = {
                    skipped = update.versionCode
                    PluginUpdateSkipStore.markSkipped(context, update.versionCode)
                    remote = null
                }) { Text("跳过此版本") }
            }
        },
    )
}

private fun stringResourcePluginUpdate(update: RemotePluginInfo): String =
    update.title.takeIf { it.isNotBlank() } ?: "发现 ADB 插件新版本 ${update.versionName}"