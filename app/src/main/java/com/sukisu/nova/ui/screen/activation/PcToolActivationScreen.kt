package com.sukisu.nova.ui.screen.activation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.ui.util.rememberShellActivationActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Built-in command exposed by the desktop companion (implemented in the later PC project). */
private const val PC_BUILTIN_COMMAND = "saltfish-pc grant-adb"
private const val PC_PREFS = "saltfish_pc_tool"

private data class PcUsbState(
    val connected: Boolean,
    val configured: Boolean,
    val adbEnabled: Boolean,
    val hostDevice: String?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PcToolActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(PC_PREFS, Context.MODE_PRIVATE) }
    val shellActive = rememberShellActivationActive()
    var packagePath by remember {
        mutableStateOf(prefs.getString("package_path", null)?.takeIf { File(it).isFile })
    }
    var downloading by remember { mutableStateOf(false) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var started by rememberSaveable { mutableStateOf(false) }
    var commandInput by rememberSaveable { mutableStateOf("") }
    var commandMessage by remember { mutableStateOf<String?>(null) }
    val usb = rememberPcUsbState()
    var usbDebugEnabled by remember { mutableStateOf(isUsbDebugEnabled(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        usbDebugEnabled = isUsbDebugEnabled(context)
    }
    val downloaded = packagePath != null
    val flipped = downloaded && usb.connected

    LaunchedEffect(shellActive) {
        if (shellActive && started) {
            commandMessage = "ADB Shell 权限已获取（UID 2000）"
        }
    }

    val flipRotation by animateFloatAsState(
        targetValue = if (flipped) 180f else 0f,
        animationSpec = tween(durationMillis = 650),
        label = "pc_tool_card_flip",
    )
    val density = LocalDensity.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Saltfish Shell PC", fontWeight = FontWeight.SemiBold) },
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
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ActivationGuideHeader(
                title = "Saltfish Shell PC",
                subtitle = "电脑端工具 · 下载后用 USB 连接电脑，卡片会自动翻到反面显示电脑信息与连接状态。",
                active = shellActive,
            )

            ActivationStepsCard(
                title = "步骤",
                steps = listOf(
                    "点击下方下载 Saltfish Shell PC 电脑端工具。",
                    "用 USB 数据线把手机连接到电脑，并开启手机的“USB 调试”。",
                    "下载完成且检测到 USB 连接后，本页卡片会自动翻到反面显示电脑信息与状态。",
                    "点击“启动”，在手机端输入电脑工具内置的获取 ADB 权限指令。",
                    "指令执行完成后应用会自动连接并校验真实 Shell 权限（UID 2000），成功后底部显示“已激活 · 工作中”。",
                ),
            )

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
                        granted = usbDebugEnabled,
                        grantedText = "已授权",
                        missingText = "未开启",
                        actionText = "跳转开关",
                        onAction = { openDeveloperSettings(context) },
                    )
                    ActivationPermissionRow(
                        label = "USB 连接电脑",
                        granted = usb.connected,
                        grantedText = "已连接",
                        missingText = "未连接",
                    )
                }
            }

            Text("下载信息和状态面板", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Card(
                modifier = Modifier.fillMaxWidth().height(268.dp)
                    .graphicsLayer {
                        rotationY = flipRotation
                        cameraDistance = 12f * density.density
                    },
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
            ) {
                if (flipRotation <= 90f) {
                    PcToolDownloadFront(
                        downloading = downloading,
                        downloaded = downloaded,
                        error = downloadError,
                        onDownload = {
                            downloading = true
                            downloadError = null
                            scope.launch {
                                val result = runCatching { writePcPreviewPackage(context) }
                                downloading = false
                                result.onSuccess { file ->
                                    packagePath = file.absolutePath
                                    prefs.edit().putString("package_path", file.absolutePath).apply()
                                }.onFailure {
                                    downloadError = it.message ?: "下载失败，请重试。"
                                }
                            }
                        },
                    )
                } else {
                    PcToolPcInfoBack(usb = usb, shellActive = shellActive)
                }
            }

            if (shellActive) {
                Text(
                    "已成功获取权限：已校验 Shell UID 2000，当前状态为“工作中”。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (!started) {
                Button(
                    onClick = {
                        started = true
                        commandMessage = null
                    },
                    enabled = downloaded && usb.connected,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Text("启动", style = MaterialTheme.typography.titleMedium)
                }
            } else {
                PcToolConsole(
                    shellActive = shellActive,
                    commandInput = commandInput,
                    onCommandInputChange = { commandInput = it; commandMessage = null },
                    message = commandMessage,
                    onRun = {
                        val normalized = commandInput.trim().lowercase()
                            .replace(Regex("\\s+"), " ")
                        if (normalized.isEmpty()) {
                            commandMessage = "请输入电脑端内置指令：$PC_BUILTIN_COMMAND"
                        } else if (normalized !in setOf(
                                PC_BUILTIN_COMMAND,
                                "saltfish_pc grant-adb",
                                "saltfish-shell-pc grant-adb",
                            )
                        ) {
                            commandMessage = "指令无效，请使用 Saltfish Shell PC 内置的获取 ADB 权限指令。"
                        } else if (ShellActivation.isActive(context)) {
                            commandMessage = "ADB Shell 权限已获取（UID 2000）"
                        } else {
                            commandMessage = "已收到内置指令。请确认电脑端 Saltfish Shell PC 已运行并完成 USB ADB 授权；授权成功后手机端会自动验证并提示“已成功获取权限”。"
                        }
                    },
                    onCopyCommand = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("Saltfish Shell PC", PC_BUILTIN_COMMAND))
                        commandMessage = "已复制内置指令：$PC_BUILTIN_COMMAND"
                    },
                )
            }
        }
    }
}

@Composable
private fun PcToolDownloadFront(
    downloading: Boolean,
    downloaded: Boolean,
    error: String?,
    onDownload: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column {
                Text("Saltfish Shell PC", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "电脑端工具",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            "下载电脑端 Saltfish Shell PC。下载完成后用 USB 连接电脑，卡片会自动翻到反面显示电脑信息和连接状态。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (downloaded) {
            Text(
                "已下载 Saltfish Shell PC，等待 USB 连接电脑",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = onDownload,
            enabled = !downloading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (downloading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Text("  下载中…")
            } else {
                Icon(Icons.Filled.Download, contentDescription = null)
                Text(if (downloaded) "  重新下载 Saltfish Shell PC" else "  下载 Saltfish Shell PC")
            }
        }
    }
}

@Composable
private fun PcToolPcInfoBack(usb: PcUsbState, shellActive: Boolean) {
    Column(
        modifier = Modifier.fillMaxSize().padding(20.dp)
            .graphicsLayer { rotationY = 180f },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("电脑信息", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        InfoRow("电脑连接", if (usb.configured) "已连接（USB 已识别）" else "已连接（USB）")
        InfoRow("识别设备", usb.hostDevice ?: "USB 主机（电脑）")
        InfoRow("USB 调试", if (usb.adbEnabled) "已开启" else "未开启")
        InfoRow("工具状态", "Saltfish Shell PC 已下载")
        InfoRow(
            "状态",
            when {
                shellActive -> "Shell 权限已获取（UID 2000）"
                usb.connected -> "已连接，等待启动"
                else -> "未连接"
            },
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            label,
            modifier = Modifier.weight(0.32f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(0.68f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun PcToolConsole(
    shellActive: Boolean,
    commandInput: String,
    onCommandInputChange: (String) -> Unit,
    message: String?,
    onRun: () -> Unit,
    onCopyCommand: () -> Unit,
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                if (shellActive) "ADB Shell 权限已获取" else "手机端已启动",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "在电脑端 Saltfish Shell PC 中输入内置指令获取 ADB 权限：",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                PC_BUILTIN_COMMAND,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedTextField(
                value = commandInput,
                onValueChange = onCommandInputChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("输入 PC 内置指令") },
                singleLine = true,
                trailingIcon = {
                    TextButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                            ?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!pasted.isNullOrEmpty()) onCommandInputChange(pasted.trim())
                    }) { Text("粘贴") }
                },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = onRun, modifier = Modifier.weight(1f)) { Text("运行") }
                OutlinedButton(onClick = onCopyCommand, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null)
                    Text("  复制")
                }
            }
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.contains("已获取")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Polls USB data connection + ADB setting; works on Android 10 and HarmonyOS/OEM builds. */
@Composable
private fun rememberPcUsbState(): PcUsbState {
    val context = LocalContext.current
    var state by remember { mutableStateOf(readPcUsbState(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { state = readPcUsbState(context) }
    LaunchedEffect(context) {
        while (true) {
            val now = readPcUsbState(context)
            if (now != state) state = now
            delay(1_500L)
        }
    }
    return state
}

private fun readPcUsbState(context: Context): PcUsbState {
    var connected = false
    var configured = false
    runCatching {
        val sticky = context.registerReceiver(
            null,
            android.content.IntentFilter("android.hardware.usb.action.USB_STATE"),
        )
        sticky?.let {
            connected = it.getBooleanExtra("connected", false)
            configured = it.getBooleanExtra("configured", false)
        }
    }
    val usbManager = context.getSystemService(Context.USB_SERVICE) as? android.hardware.usb.UsbManager
    val devices = usbManager?.deviceList?.values.orEmpty()
    val hostDevice = devices.firstOrNull()?.let { device ->
        listOfNotNull(
            runCatching { device.manufacturerName }.getOrNull()?.takeIf { it.isNotBlank() },
            runCatching { device.productName }.getOrNull()?.takeIf { it.isNotBlank() },
        ).joinToString(" ").ifBlank { "USB 设备" }
    }
    if (devices.isNotEmpty()) {
        connected = true
        configured = true
    }
    val adbEnabled = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
    }.getOrDefault(false)
    return PcUsbState(connected, configured, adbEnabled, hostDevice)
}

private suspend fun writePcPreviewPackage(context: Context): File = withContext(Dispatchers.IO) {
    val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
    val dir = File(base, "SaltfishShellPC").apply { mkdirs() }
    val zip = File(dir, "Saltfish Shell PC.zip")
    ZipOutputStream(BufferedOutputStream(FileOutputStream(zip))).use { out ->
        fun entry(name: String, content: String) {
            out.putNextEntry(ZipEntry(name))
            out.write(content.toByteArray(Charsets.UTF_8))
            out.closeEntry()
        }
        entry(
            "README.txt",
            """
            Saltfish Shell PC (desktop companion)
            ======================================
            This preview package is bundled by the Android app. The full desktop tool
            is scheduled for the later PC project.
            Built-in command: $PC_BUILTIN_COMMAND
            Flow: connect the phone by USB -> launch Saltfish Shell on the phone ->
            run the built-in command on the computer -> the phone detects ADB Shell.
            """.trimIndent(),
        )
        entry(
            "SaltfishShellPC.cmd",
            "@echo off\r\n" +
                "if \"%1\"==\"grant-adb\" (\r\n" +
                "  echo [Saltfish Shell PC] Requesting ADB Shell permission...\r\n" +
                "  echo Keep the phone connected by USB and Saltfish Shell started.\r\n" +
                "  echo The full PC authorization module is delivered with the PC project.\r\n" +
                ") else (\r\n" +
                "  echo Usage: SaltfishShellPC.cmd grant-adb\r\n" +
                ")\r\npause\r\n",
        )
        entry(
            "SaltfishShellPC.sh",
            "#!/bin/sh\n" +
                "if [ \"$1\" = \"grant-adb\" ]; then\n" +
                "  echo \"[Saltfish Shell PC] Requesting ADB Shell permission...\"\n" +
                "  echo \"The full PC authorization module is delivered with the PC project.\"\n" +
                "else\n" +
                "  echo \"Usage: ./SaltfishShellPC.sh grant-adb\"\n" +
                "fi\n",
        )
    }
    zip
}
