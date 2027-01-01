package com.sukisu.nova.ui.screen.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.sukisu.nova.ui.component.material.JellySwitch as Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.adbplugin.AdbPluginManager
import com.sukisu.nova.adbplugin.PluginUpdateChecker
import com.sukisu.nova.adbplugin.RemotePluginInfo
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.R
import com.sukisu.nova.data.repository.AppUpdateChannelPreference
import com.sukisu.nova.data.repository.UpdateServerMonitor
import com.sukisu.nova.ui.component.AppUpdateBottomSheet
import com.sukisu.nova.ui.component.LanguagePickerDialog
import com.sukisu.nova.ui.component.AppUpdateChecker
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.screen.about.AuthorProfileSheet
import com.sukisu.nova.ui.screen.xianyuroot.XianyuRootSession
import com.sukisu.nova.ui.screen.xianyuroot.XianyuTempRootScreen
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.util.findActivity
import com.sukisu.nova.ui.util.module.LatestVersionInfo
import kotlin.random.Random
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSettingsScreen(
    onBack: () -> Unit,
    onOpenRepository: () -> Unit,
    onJoinGroup: () -> Unit,
    onOpenAbout: () -> Unit = {},
    onStartTempRootTerminal: () -> Unit = {},
) {
    val context = LocalContext.current
    var languageDialogVisible by remember { mutableStateOf(false) }
    var betaChannel by remember {
        mutableStateOf(AppUpdateChannelPreference.load(context))
    }
    var selectedLanguage by remember { mutableStateOf(LocaleHelper.getCurrentLanguage(context)) }
    var contactDialogVisible by remember { mutableStateOf(false) }
    var captchaDialogVisible by remember { mutableStateOf(false) }
    var emailDialogVisible by remember { mutableStateOf(false) }
    var authorProfileVisible by remember { mutableStateOf(false) }
    var xianyuRootVisible by remember { mutableStateOf(false) }
    var captchaFirst by remember { mutableStateOf(0) }
    var captchaSecond by remember { mutableStateOf(0) }
    var captchaInput by remember { mutableStateOf("") }
    var captchaError by remember { mutableStateOf(false) }
    var updateChecking by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<LatestVersionInfo?>(null) }
    var pluginVersion by remember { mutableStateOf(AdbPluginManager.installedVersionName()) }
    var pluginDialogVisible by remember { mutableStateOf(false) }
    var pluginDownloading by remember { mutableStateOf(false) }
    var pluginProgress by remember { mutableStateOf(0f) }
    var pluginError by remember { mutableStateOf<String?>(null) }
    var pluginChecking by remember { mutableStateOf(false) }
    var pluginRemote by remember { mutableStateOf<RemotePluginInfo?>(null) }
    val serverState by UpdateServerMonitor.state.collectAsState()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        pluginVersion = AdbPluginManager.installedVersionName()
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val currentVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val noUpdateText = stringResource(R.string.app_update_no_update)
    val checkFailedPrefix = stringResource(R.string.app_update_check_failed, "")

    fun checkForUpdates() {
        if (updateChecking) return
        updateChecking = true
        scope.launch {
            val result = AppUpdateChecker.check(betaChannel)
            updateChecking = false
            result.fold(
                onSuccess = { info ->
                    if (info == null) {
                        scope.launch { snackbarHostState.showSnackbar(noUpdateText) }
                    } else {
                        availableUpdate = info
                    }
                },
                onFailure = { error ->
                    val reason = error.message?.takeIf { it.isNotBlank() } ?: "network error"
                    scope.launch { snackbarHostState.showSnackbar(checkFailedPrefix + reason) }
                },
            )
        }
    }

    val languages = remember {
        listOf(LocaleHelper.SYSTEM) + LocaleHelper.SUPPORTED_TAGS
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_more), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            MoreSettingsSection(stringResource(R.string.app_settings_section_language)) {
                MoreSettingsRow(
                    title = stringResource(R.string.settings_language),
                    summary = stringResource(R.string.settings_language_summary),
                    icon = { Icon(Icons.Rounded.Language, contentDescription = null) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (selectedLanguage.isEmpty()) stringResource(R.string.settings_language_system)
                                else LocaleHelper.displayName(selectedLanguage),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
                        }
                    },
                    onClick = { languageDialogVisible = true },
                )
            }

            MoreSettingsSection(stringResource(R.string.app_settings_section_update)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            stringResource(R.string.app_update_beta_title),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            stringResource(R.string.app_update_beta_summary),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = betaChannel,
                        onCheckedChange = { enabled ->
                            betaChannel = enabled
                            AppUpdateChannelPreference.setBetaEnabled(context, enabled)
                        },
                    )
                }
                MoreSettingsRow(
                    title = stringResource(R.string.update_main_app_title),
                    summary = if (updateChecking) {
                        stringResource(R.string.app_update_checking_summary)
                    } else when (serverState.connected) {
                        true -> "服务器已连接 · 最新版本v${serverState.latestVersion}\n点击检测更新"
                        false -> "服务器未连接\n点击检测更新"
                        null -> "正在连接服务器…\n点击检测更新"
                    },
                    icon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = {
                        UpdateServerMonitor.refresh(context)
                        checkForUpdates()
                    },
                )
                MoreSettingsRow(
                    title = stringResource(R.string.update_plugin_title),
                    summary = stringResource(
                        R.string.update_plugin_summary,
                        pluginVersion,
                        when {
                            pluginChecking -> stringResource(R.string.update_plugin_checking)
                            pluginRemote != null -> pluginRemote!!.versionName
                            else -> stringResource(R.string.update_plugin_tap_check)
                        },
                    ),
                    icon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = {
                        if (!pluginChecking) {
                        pluginVersion = AdbPluginManager.installedVersionName()
                        pluginChecking = true
                        scope.launch {
                            val result = PluginUpdateChecker.check()
                            pluginChecking = false
                            result.fold(
                                onSuccess = { remote ->
                                    if (remote == null) {
                                        snackbarHostState.showSnackbar(context.getString(R.string.update_plugin_latest, pluginVersion))
                                    } else {
                                        pluginRemote = remote
                                        val appCode = BuildConfig.VERSION_CODE.toLong()
                                        val installedCode = AdbPluginManager.installedVersionCode()
                                        when {
                                            remote.minAppVersionCode > appCode -> {
                                                snackbarHostState.showSnackbar(
                                                    context.getString(
                                                        R.string.update_plugin_requires_app,
                                                        remote.versionName,
                                                    )
                                                )
                                            }
                                            remote.versionCode > installedCode -> {
                                                pluginError = null
                                                pluginProgress = 0f
                                                pluginDialogVisible = true
                                            }
                                            else -> snackbarHostState.showSnackbar(
                                                context.getString(R.string.update_plugin_latest, pluginVersion)
                                            )
                                        }
                                    }
                                },
                                onFailure = { error ->
                                    snackbarHostState.showSnackbar(
                                        context.getString(
                                            R.string.app_update_check_failed,
                                            error.message ?: "network error",
                                        )
                                    )
                                },
                            )
                        }
                        }
                    },
                )
            }

            MoreSettingsSection("Shell 工具") {
                MoreSettingsRow(
                    title = "咸鱼临时 Root",
                    summary = "KSU 适配 · 临时 Root · 终端自动执行",
                    icon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = { xianyuRootVisible = true },
                )
            }

            MoreSettingsSection(stringResource(R.string.app_settings_section_contact)) {
                MoreSettingsRow(
                    title = stringResource(R.string.settings_open_source),
                    summary = stringResource(R.string.settings_open_source_desc),
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_github),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = onOpenRepository,
                )
                MoreSettingsRow(
                    title = stringResource(R.string.settings_join_qq),
                    summary = stringResource(R.string.settings_qq_group_summary),
                    icon = {
                        Image(
                            painter = painterResource(R.drawable.ic_qq_official),
                            contentDescription = "QQ",
                            modifier = Modifier.size(30.dp),
                        )
                    },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = onJoinGroup,
                )
                MoreSettingsRow(
                    title = stringResource(R.string.settings_feedback),
                    summary = stringResource(R.string.settings_feedback_desc),
                    icon = { Icon(Icons.Rounded.Email, contentDescription = null) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = { contactDialogVisible = true },
                )
            }

            MoreSettingsSection(stringResource(R.string.app_settings_section_about)) {
                MoreSettingsRow(
                    title = stringResource(R.string.app_settings_about_app),
                    summary = stringResource(R.string.app_settings_about_app_summary),
                    icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = onOpenAbout,
                )
                MoreSettingsRow(
                    title = stringResource(R.string.app_settings_author_home),
                    summary = stringResource(R.string.app_settings_author_home_summary),
                    icon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                    trailing = {
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = { authorProfileVisible = true },
                )
            }
        }
    }

    if (languageDialogVisible) {
        LanguagePickerDialog(
            currentTag = selectedLanguage,
            onDismiss = { languageDialogVisible = false },
            onSelect = { tag ->
                selectedLanguage = tag
                LocaleHelper.setLanguage(context, tag)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    context.findActivity()?.recreate()
                }
            },
        )
    }

    if (pluginDialogVisible) {
        AlertDialog(
            onDismissRequest = { if (!pluginDownloading) pluginDialogVisible = false },
            title = { Text(stringResource(R.string.update_plugin_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(
                            R.string.update_plugin_dialog_text,
                            pluginVersion,
                            pluginRemote?.versionName ?: AdbPluginManager.PLUGIN_VERSION_NAME,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    pluginRemote?.changelog?.takeIf { it.isNotBlank() }?.let { changelog ->
                        Text(
                            changelog,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (pluginDownloading) {
                        Text(
                            stringResource(
                                R.string.update_plugin_downloading,
                            ) + " " + "${(pluginProgress.coerceIn(0f, 1f) * 100).toInt()}%",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                        )
                        LinearWavyProgressIndicator(
                            progress = { pluginProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    pluginError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                if (!pluginDownloading) {
                    TextButton(
                        enabled = true,
                        onClick = {
                            pluginDownloading = true
                            pluginError = null
                            pluginProgress = 0f
                            scope.launch {
                                val remote = pluginRemote
                                val result = if (remote != null) {
                                    AdbPluginManager.downloadAndInstallPlugin(remote) { done, total ->
                                        if (total > 0L) {
                                            scope.launch { pluginProgress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) }
                                        }
                                    }
                                } else {
                                    AdbPluginManager.downloadAndInstallPlugin { done, total ->
                                        if (total > 0L) {
                                            scope.launch { pluginProgress = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) }
                                        }
                                    }
                                }
                                pluginDownloading = false
                                result.onSuccess {
                                    pluginDialogVisible = false
                                    pluginVersion = AdbPluginManager.installedVersionName()
                                    scope.launch {
                                        snackbarHostState.showSnackbar(context.getString(R.string.update_plugin_installer_opened))
                                    }
                                }.onFailure { error ->
                                    pluginError = error.message ?: "插件更新失败"
                                }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.update_plugin_install))
                    }
                }
            },
            dismissButton = {
                if (!pluginDownloading) {
                    TextButton(onClick = { pluginDialogVisible = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            },
        )
    }

    availableUpdate?.let { update ->
        AppUpdateBottomSheet(
            update = update,
            forceUpdate = update.forceUpdate,
            onDismiss = { availableUpdate = null },
            onSkip = { availableUpdate = null },
        )
    }

    if (xianyuRootVisible) {
        Dialog(
            onDismissRequest = { xianyuRootVisible = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            XianyuTempRootScreen(
                onBack = { xianyuRootVisible = false },
                onStartTerminal = { script ->
                    xianyuRootVisible = false
                    XianyuRootSession.pendingScript = script
                    onStartTempRootTerminal()
                },
            )
        }
    }

    if (authorProfileVisible) {
        AuthorProfileSheet(onDismiss = { authorProfileVisible = false })
    }

    if (contactDialogVisible) {
        AlertDialog(
            onDismissRequest = { contactDialogVisible = false },
            title = { Text(stringResource(R.string.settings_feedback_pending_title)) },
            text = { Text(stringResource(R.string.settings_feedback_pending_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        contactDialogVisible = false
                        captchaFirst = Random.nextInt(1, 10)
                        captchaSecond = Random.nextInt(1, 10)
                        captchaInput = ""
                        captchaError = false
                        captchaDialogVisible = true
                    },
                ) {
                    Text(stringResource(R.string.settings_feedback_email_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { contactDialogVisible = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    if (captchaDialogVisible) {
        AlertDialog(
            onDismissRequest = { captchaDialogVisible = false },
            title = { Text(stringResource(R.string.settings_feedback_verify_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = captchaInput,
                        onValueChange = { captchaInput = it.filter(Char::isDigit).take(2) },
                        label = {
                            Text(stringResource(R.string.settings_feedback_captcha_question, captchaFirst, captchaSecond))
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    if (captchaError) {
                        Text(
                            stringResource(R.string.settings_feedback_captcha_error),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (captchaInput.toIntOrNull() == captchaFirst + captchaSecond) {
                            captchaDialogVisible = false
                            emailDialogVisible = true
                        } else {
                            captchaError = true
                        }
                    },
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { captchaDialogVisible = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }

    if (emailDialogVisible) {
        val email = stringResource(R.string.settings_feedback_email)
        AlertDialog(
            onDismissRequest = { emailDialogVisible = false },
            title = { Text(stringResource(R.string.settings_feedback_email_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(email, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.settings_feedback_email_desc), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$email")).apply {
                                    putExtra(Intent.EXTRA_SUBJECT, "Saltfish Shell Bug Feedback")
                                },
                            )
                        }.onFailure {
                            Toast.makeText(context, R.string.settings_feedback_email_open_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text(stringResource(R.string.settings_feedback_send_email))
                }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("feedback email", email))
                            Toast.makeText(context, R.string.settings_feedback_email_copied, Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text(stringResource(R.string.settings_feedback_copy_email))
                    }
                    TextButton(onClick = { emailDialogVisible = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                }
            },
        )
    }
}

@Composable
private fun MoreSettingsSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = title,
                modifier = Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 2.dp),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

@Composable
private fun MoreSettingsRow(
    title: String,
    summary: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        icon()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}