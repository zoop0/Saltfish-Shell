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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
import com.sukisu.nova.R
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.data.model.AppUpdateManifestParser
import com.sukisu.nova.data.repository.AppUpdateChannelPreference
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.component.AppUpdateRequest
import com.sukisu.nova.ui.component.BETA_UPDATE_MANIFEST_URL
import com.sukisu.nova.ui.component.STABLE_UPDATE_MANIFEST_URL
import com.sukisu.nova.ui.component.material.TopBarBackButton
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.util.findActivity
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSettingsScreen(
    onBack: () -> Unit,
    onOpenRepository: () -> Unit,
    onJoinGroup: () -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    var languageMenuExpanded by remember { mutableStateOf(false) }
    var betaChannel by remember {
        mutableStateOf(AppUpdateChannelPreference.load(context))
    }
    var selectedLanguage by remember { mutableStateOf(LocaleHelper.getCurrentLanguage(context)) }
    var contactDialogVisible by remember { mutableStateOf(false) }
    var captchaDialogVisible by remember { mutableStateOf(false) }
    var emailDialogVisible by remember { mutableStateOf(false) }
    var captchaFirst by remember { mutableStateOf(0) }
    var captchaSecond by remember { mutableStateOf(0) }
    var captchaInput by remember { mutableStateOf("") }
    var captchaError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var updateDialogVisible by remember { mutableStateOf(false) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateStatusText by remember { mutableStateOf<String?>(null) }
    var updateAvailableVersion by remember { mutableStateOf<String?>(null) }
    fun checkForUpdates() {
        updateChecking = true
        updateStatusText = "正在连接后台检查更新…"
        updateAvailableVersion = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder()
                        .url(if (betaChannel) BETA_UPDATE_MANIFEST_URL else STABLE_UPDATE_MANIFEST_URL)
                        .header("Cache-Control", "no-cache")
                        .build()
                    ksuApp.okhttpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        AppUpdateManifestParser.parse(response.body.string(), BuildConfig.APPLICATION_ID)
                    }
                }
            }
            updateChecking = false
            val info = result.getOrNull()
            when {
                result.isFailure -> updateStatusText = "连接后台失败：${result.exceptionOrNull()?.message ?: "网络错误"}"
                info == null -> updateStatusText = if (betaChannel) "后台当前没有推送可用的测试版（实验版）。" else "后台当前没有推送可用的正式版，已是最新。"
                info.versionCode > BuildConfig.VERSION_CODE.toLong() -> {
                    updateAvailableVersion = info.versionName
                    updateStatusText = "后台已推送新版本 ${info.versionName}（${info.versionCode}）\n${info.changelog.ifBlank { "暂无更新说明" }}"
                }
                else -> updateStatusText = "后台最新版本为 ${info.versionName}，当前已是最新版本。"
            }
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
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Language, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            stringResource(R.string.settings_language),
                            modifier = Modifier.padding(start = 10.dp).weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Box {
                            TextButton(onClick = { languageMenuExpanded = true }) {
                                Text(
                                    if (selectedLanguage.isEmpty()) stringResource(R.string.settings_language_system)
                                    else LocaleHelper.displayName(selectedLanguage),
                                )
                            }
                            DropdownMenu(
                                expanded = languageMenuExpanded,
                                onDismissRequest = { languageMenuExpanded = false },
                            ) {
                                languages.forEach { tag ->
                                    val label = if (tag.isEmpty()) {
                                        stringResource(R.string.settings_language_system)
                                    } else {
                                        LocaleHelper.displayName(tag)
                                    }
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        leadingIcon = {
                                            RadioButton(selected = selectedLanguage == tag, onClick = null)
                                        },
                                        onClick = {
                                            selectedLanguage = tag
                                            languageMenuExpanded = false
                                            LocaleHelper.setLanguage(context, tag)
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                                context.findActivity()?.recreate()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Text(
                        stringResource(R.string.settings_language_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            MoreSettingsAction(
                title = stringResource(R.string.settings_open_source),
                summary = stringResource(R.string.settings_open_source_desc),
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_github),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                },
                onClick = onOpenRepository,
            )
            MoreSettingsAction(
                title = stringResource(R.string.settings_join_qq),
                summary = stringResource(R.string.settings_qq_group_summary),
                icon = {
                    Image(
                        painter = painterResource(R.drawable.ic_qq_official),
                        contentDescription = "QQ",
                        modifier = Modifier.size(30.dp),
                    )
                },
                onClick = onJoinGroup,
            )
            MoreSettingsAction(
                title = stringResource(R.string.settings_feedback),
                summary = stringResource(R.string.settings_feedback_desc),
                icon = { Icon(Icons.Rounded.Email, contentDescription = null) },
                onClick = { contactDialogVisible = true },
            )
            MoreSettingsAction(
                title = "检测更新",
                summary = if (betaChannel) "当前通道：测试版（实验版 / CI），由后台推送" else "当前通道：正式版，由后台推送",
                icon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                onClick = {
                    updateDialogVisible = true
                    checkForUpdates()
                },
            )
            MoreSettingsAction(
                title = "关于",
                summary = "关于 Saltfish Shell 与作者信息",
                icon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                onClick = { navigator.push(Route.About) },
            )
        }
    }

    if (updateDialogVisible) {
        AlertDialog(
            onDismissRequest = { updateDialogVisible = false },
            title = { Text("检测更新（后台推送）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "当前版本：${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("测试版抢先体验（实验版 / CI）", fontWeight = FontWeight.SemiBold)
                            Text(
                                "开启后从后台测试通道检查版本，相当于测试版。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = betaChannel,
                            onCheckedChange = { enabled ->
                                betaChannel = enabled
                                AppUpdateChannelPreference.setBetaEnabled(context, enabled)
                                checkForUpdates()
                            },
                        )
                    }
                    Text(
                        updateStatusText ?: "点击“立即检查”连接后台获取最新推送。",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !updateChecking,
                    onClick = { checkForUpdates() },
                ) { Text(if (updateChecking) "检查中…" else "立即检查") }
            },
            dismissButton = {
                Row {
                    updateAvailableVersion?.let {
                        TextButton(onClick = {
                            updateDialogVisible = false
                            AppUpdateRequest.requestCheck()
                        }) { Text("立即更新") }
                    }
                    TextButton(onClick = { updateDialogVisible = false }) { Text("关闭") }
                }
            },
        )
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
private fun MoreSettingsAction(
    title: String,
    summary: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
