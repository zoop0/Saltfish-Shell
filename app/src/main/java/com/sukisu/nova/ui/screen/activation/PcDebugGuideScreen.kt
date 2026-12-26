package com.sukisu.nova.ui.screen.activation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.ui.util.rememberShellActivationActive

private const val PLATFORM_TOOLS_URL = "https://developer.android.com/tools/releases/platform-tools"

internal fun isUsbDebugEnabled(context: Context): Boolean = runCatching {
    Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
}.getOrDefault(false)

internal fun openDeveloperSettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcDebugGuideScreen(
    toolMode: Boolean,
    onBack: () -> Unit,
) {
    if (toolMode) {
        PcToolActivationScreen(onBack = onBack)
        return
    }
    val context = LocalContext.current
    val shellActive = rememberShellActivationActive()
    var usbDebug by remember { mutableStateOf(isUsbDebugEnabled(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { usbDebug = isUsbDebugEnabled(context) }
    val commands = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        "adb devices\nadb pair <PHONE_IP>:<PAIRING_PORT>\n# 输入手机无线调试页显示的六位配对码\nadb connect <PHONE_IP>:<DEBUG_PORT>\nadb shell id -u"
    } else {
        "adb devices\nadb shell id -u"
    }
    val steps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        listOf(
            "在手机开发者选项中开启“USB 调试”和“无线调试”（需连接 Wi-Fi）。",
            "用 USB 数据线把手机连接到电脑，并在手机上允许该电脑的 USB 调试授权。",
            "在电脑下载并解压 platform-tools，打开命令行进入 adb 所在目录。",
            "先在手机无线调试里选择“使用配对码配对设备”，再执行下方 adb pair 命令并输入配对码。",
            "执行 adb connect 与 adb shell id -u；返回本应用，检测到 UID 2000 即激活成功。",
        )
    } else {
        listOf(
            "在手机开发者选项中开启“USB 调试”。",
            "用 USB 数据线连接电脑，并在手机上允许 USB 调试授权。",
            "在电脑下载并解压 platform-tools，打开命令行执行下方命令。",
            "返回本应用，检测到 ADB Shell（UID 2000）即激活成功。",
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("电脑激活 · 代码调试", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.activation_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ActivationGuideHeader(
                title = "电脑激活 · 代码调试",
                subtitle = "通过电脑执行配对与连接命令；本页只做引导与状态检测，不会自动跳转开发者选项。",
                active = shellActive,
            )

            ActivationStepsCard(title = "步骤", steps = steps)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("提醒的权限与状态", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    ActivationPermissionRow(
                        label = "ADB Shell 权限",
                        granted = shellActive,
                        grantedText = "已激活",
                        missingText = "未激活",
                    )
                    ActivationPermissionRow(
                        label = "USB 调试",
                        granted = usbDebug,
                        grantedText = "已授权",
                        missingText = "未开启",
                        actionText = "跳转开关",
                        onAction = { openDeveloperSettings(context) },
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("下载信息和状态面板", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    PcInfoLine("连接方式", "USB 数据线 / 代码调试")
                    PcInfoLine("所需电脑工具", "Android SDK Platform-Tools（adb）")
                    PcInfoLine("连接状态", if (shellActive) "已激活（UID 2000）" else "未激活")
                    Button(
                        onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PLATFORM_TOOLS_URL))) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null)
                        Text("  下载 ADB 工具")
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("调试指令", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("在电脑命令行依次执行：", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(commands, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(
                        onClick = { copyText(context, commands) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null)
                        Text("  复制指令")
                    }
                }
            }

            Text(
                stringResource(R.string.pc_guide_security_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
internal fun PcInfoLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

private fun copyText(context: Context, value: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("ADB commands", value))
}
