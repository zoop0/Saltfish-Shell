package com.sukisu.nova.ui.screen.activation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.sukisu.nova.BuildConfig
import com.sukisu.nova.shell.ICommandService
import com.sukisu.nova.shell.ShellIdentityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.sukisu.nova.ui.util.getRootShell
import com.topjohnwu.superuser.ShellUtils
import rikka.shizuku.Shizuku

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_PERMISSION_REQUEST = 7401
private const val ADB_START_COMMAND =
    "adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh"
private const val ROOT_START_SCRIPT = "/data/adb/shizuku/start.sh"

private enum class ActivationMode { WIRELESS, TERMINAL, COMPUTER, ROOT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(ActivationMode.WIRELESS.name) }
    var wirelessFlow by rememberSaveable { mutableStateOf("FIRST") }
    var showActivationDetails by rememberSaveable { mutableStateOf(false) }
    var wirelessExpanded by rememberSaveable { mutableStateOf(true) }
    var computerExpanded by rememberSaveable { mutableStateOf(false) }
    var computerMethod by rememberSaveable { mutableStateOf("TERMINAL") }
    var showPcToolPrompt by rememberSaveable { mutableStateOf(false) }
    var computerFlow by rememberSaveable { mutableStateOf(if (android.os.Build.VERSION.SDK_INT >= 30) "ANDROID11" else "LEGACY") }
    val activationPrefs = remember(context) { context.getSharedPreferences("saltfish_activation", Context.MODE_PRIVATE) }
    var wirelessPaired by remember { mutableStateOf(activationPrefs.getBoolean("wireless_paired", false)) }
    var serviceUid by remember { mutableIntStateOf(-1) }
    var binderReady by remember { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(false) }
    var binding by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf("") }
    var rootStarting by remember { mutableStateOf(false) }
    var showWirelessPrompt by rememberSaveable { mutableStateOf(false) }
    var pendingOpenWirelessSettings by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val args = remember(context) {
        Shizuku.UserServiceArgs(
            ComponentName(context, ShellIdentityService::class.java)
        ).daemon(false)
            .processNameSuffix("saltfish-shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    val connection = remember {
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                binding = false
                runCatching {
                    val uid = ICommandService.Stub.asInterface(binder).shellUid
                    serviceUid = uid
                    if (uid == 2000 && mode == ActivationMode.WIRELESS.name) {
                        activationPrefs.edit().putBoolean("wireless_paired", true).apply()
                        wirelessPaired = true
                    }
                    bindError = if (uid == 0 || uid == 2000) "" else "服务身份不符合要求：UID $uid"
                }.onFailure {
                    serviceUid = -1
                    bindError = it.message ?: "无法验证 Shell 身份"
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                serviceUid = -1
                binding = false
            }
        }
    }

    fun refreshStatus() {
        binderReady = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        permissionGranted = binderReady && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!binderReady) {
            serviceUid = -1
            binding = false
        }
    }

    fun isDeveloperOptionsEnabled(): Boolean =
        runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
                0,
            ) == 1
        }.getOrDefault(false)

    fun openWirelessDebugSettings() {
        val intents = listOf(
            Intent("com.android.settings.WIRELESS_DEBUGGING_SETTINGS"),
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
        )
        val intent = intents.firstOrNull { candidate ->
            candidate.resolveActivity(context.packageManager) != null
        } ?: intents.last()
        runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            bindError = it.message ?: "无法打开无线调试设置，请在系统设置中手动开启。"
        }
    }

    fun openShizuku() {
        val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (launch != null) {
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun requestOrBind() {
        refreshStatus()
        if (!binderReady) {
            Toast.makeText(context, "尚未检测到 Shizuku 服务，请先完成所选方式的激活。", Toast.LENGTH_LONG).show()
            openShizuku()
            return
        }
        if (!permissionGranted) {
            runCatching { Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST) }
                .onFailure { bindError = it.message ?: "权限申请失败" }
            return
        }
        if (serviceUid >= 0 || binding) return
        binding = true
        bindError = ""
        runCatching { Shizuku.bindUserService(args, connection) }
            .onFailure {
                binding = false
                bindError = it.message ?: "Shell 服务启动失败"
            }
    }

    LaunchedEffect(Unit) {
        while (true) {
            refreshStatus()
            delay(900)
        }
    }

    // If Developer options were disabled, wait until the user enables them in
    // system settings, then jump straight to the wireless debugging page.
    LaunchedEffect(pendingOpenWirelessSettings) {
        if (pendingOpenWirelessSettings) {
            repeat(180) {
                if (isDeveloperOptionsEnabled()) {
                    pendingOpenWirelessSettings = false
                    openWirelessDebugSettings()
                    return@LaunchedEffect
                }
                delay(1000)
            }
            pendingOpenWirelessSettings = false
            bindError = "尚未检测到开发者选项已开启。开启后再次点击“开启无线调试”即可继续。"
        }
    }

    // When the service appears, request permission automatically. Once granted,
    // bind the Shell identity service without requiring another tap.
    LaunchedEffect(binderReady, permissionGranted) {
        if (binderReady && !permissionGranted) {
            runCatching { Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST) }
                .onFailure { bindError = it.message ?: "权限申请失败" }
        } else if (binderReady && permissionGranted && serviceUid < 0 && !binding) {
            binding = true
            bindError = ""
            runCatching { Shizuku.bindUserService(args, connection) }
                .onFailure {
                    binding = false
                    bindError = it.message ?: "Shell 服务启动失败"
                }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (binding || serviceUid >= 0) {
                runCatching { Shizuku.unbindUserService(args, connection, true) }
            }
        }
    }

    val selectedMode = runCatching { ActivationMode.valueOf(mode) }.getOrDefault(ActivationMode.WIRELESS)

    if (showPcToolPrompt) {
        AlertDialog(
            onDismissRequest = { showPcToolPrompt = false },
            title = { Text("安装电脑版工具") },
            text = { Text("此方式需要在电脑上安装咸鱼 Shell PC 助手，再通过 USB ADB 或已配对的无线 ADB 连接手机。") },
            confirmButton = {
                TextButton(onClick = {
                    showPcToolPrompt = false
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/zoop0/salted-shizuku/releases/latest")))
                    }.onFailure { bindError = it.message ?: "无法打开电脑版工具下载页" }
                }) { Text("前往下载") }
            },
            dismissButton = { TextButton(onClick = { showPcToolPrompt = false }) { Text("稍后") } },
        )
    }

    if (showWirelessPrompt) {
        AlertDialog(
            onDismissRequest = { showWirelessPrompt = false },
            title = { Text("开启无线调试") },
            text = {
                Text(
                    if (isDeveloperOptionsEnabled()) {
                        "即将打开系统无线调试设置。请在系统页面确认开启无线调试；返回后应用会自动检测并继续。"
                    } else {
                        "当前尚未开启开发者选项。点“确定”后先进入开发者选项；开启后会自动跳转到无线调试页面。"
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showWirelessPrompt = false
                        if (android.os.Build.VERSION.SDK_INT < 30) {
                            bindError = "无线调试配对需要 Android 11 或更高版本。"
                        } else if (isDeveloperOptionsEnabled()) {
                            openWirelessDebugSettings()
                        } else {
                            pendingOpenWirelessSettings = true
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure {
                                pendingOpenWirelessSettings = false
                                bindError = it.message ?: "无法打开开发者选项"
                            }
                        }
                    }
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showWirelessPrompt = false }) { Text("取消") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (showActivationDetails) "激活咸鱼 Shell" else "请选择您的激活方式") },
                navigationIcon = {
                    IconButton(onClick = { if (showActivationDetails) showActivationDetails = false else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!showActivationDetails) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActivationChoiceRow("无线调试", selectedMode == ActivationMode.WIRELESS, wirelessExpanded, { wirelessExpanded = !wirelessExpanded })
                    if (wirelessExpanded) {
                        ActivationSubChoice("调试激活", selectedMode == ActivationMode.WIRELESS && wirelessFlow == "FIRST") {
                            mode = ActivationMode.WIRELESS.name
                            wirelessFlow = "FIRST"
                        }
                        if (wirelessPaired) {
                            ActivationSubChoice("免调试激活", selectedMode == ActivationMode.WIRELESS && wirelessFlow == "QUICK") {
                                mode = ActivationMode.WIRELESS.name
                                wirelessFlow = "QUICK"
                            }
                        }
                    }
                    ActivationChoiceRow("终端激活", selectedMode == ActivationMode.TERMINAL, null, {
                        mode = ActivationMode.TERMINAL.name
                    }, enabled = android.os.Build.VERSION.SDK_INT < 30)
                    ActivationChoiceRow("电脑 ADB", selectedMode == ActivationMode.COMPUTER, computerExpanded, { computerExpanded = !computerExpanded })
                    if (computerExpanded) {
                        ActivationSubChoice("电脑终端激活", selectedMode == ActivationMode.COMPUTER && computerMethod == "TERMINAL") {
                            mode = ActivationMode.COMPUTER.name
                            computerMethod = "TERMINAL"
                        }
                        ActivationSubChoice("工具激活", selectedMode == ActivationMode.COMPUTER && computerMethod == "TOOL") {
                            mode = ActivationMode.COMPUTER.name
                            computerMethod = "TOOL"
                            showPcToolPrompt = true
                        }
                    }
                    ActivationChoiceRow("Root 激活", selectedMode == ActivationMode.ROOT, null, {
                        mode = ActivationMode.ROOT.name
                    })
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { showActivationDetails = true },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(50),
                ) { Text("激活") }
            } else {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            if (serviceUid == 0 || serviceUid == 2000) Icons.Default.CheckCircle else Icons.Default.Security,
                            contentDescription = null,
                            tint = if (serviceUid == 0 || serviceUid == 2000) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (serviceUid == 0 || serviceUid == 2000) "Shell 已启动" else "Shell 尚未启动",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text(
                        when {
                            serviceUid == 0 -> "已连接 Root 身份（UID 0）"
                            serviceUid == 2000 -> "已连接 ADB Shell 身份（UID 2000）"
                            binding -> "正在连接 Shell 服务……"
                            binderReady && permissionGranted -> "Shizuku 已运行，正在连接咸鱼 Shell 服务。"
                            binderReady -> "已检测到 Shizuku，正在申请本应用授权。"
                            else -> "选择一种激活方式。连接成功后会自动检测服务并申请授权。"
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (bindError.isNotBlank()) {
                        Text(bindError, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Text("选择激活方式", style = MaterialTheme.typography.titleMedium)
            ModeCard(
                selected = selectedMode == ActivationMode.WIRELESS,
                title = "无线调试",
                subtitle = if (android.os.Build.VERSION.SDK_INT >= 30) {
                    "Android 11 及以上 · 手机直接启动，无需电脑"
                } else {
                    "当前系统不支持无线调试启动，请使用电脑或 Root"
                },
                icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                onClick = { mode = ActivationMode.WIRELESS.name },
            )
            ModeCard(
                selected = selectedMode == ActivationMode.COMPUTER,
                title = "连接电脑",
                subtitle = if (android.os.Build.VERSION.SDK_INT >= 30) {
                    "Android 11 及以上支持 USB ADB / 无线 ADB"
                } else {
                    "Android 10 及以下使用 USB ADB"
                },
                icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                onClick = { mode = ActivationMode.COMPUTER.name },
            )
            ModeCard(
                selected = selectedMode == ActivationMode.ROOT,
                title = "Root 启动",
                subtitle = "设备已经 Root 时，无需配对或连接电脑",
                icon = { Icon(Icons.Default.Security, contentDescription = null) },
                onClick = { mode = ActivationMode.ROOT.name },
            )

            when (selectedMode) {
                ActivationMode.WIRELESS -> {
                    Text("无线调试启动", style = MaterialTheme.typography.titleMedium)
                    if (android.os.Build.VERSION.SDK_INT < 30) {
                        Text(
                            "Android 10 及以下没有系统无线调试配对服务，请改用“连接电脑”或“Root 启动”。",
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        ModeCard(
                            selected = wirelessFlow == "QUICK",
                            title = "免重复配对快捷启动",
                            subtitle = if (wirelessPaired) {
                                "已记录此设备曾通过无线调试连接；重启后无需再次输入配对码"
                            } else {
                                "首次配对后会保存授权；之后启动服务无需重复配对"
                            },
                            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                            onClick = { wirelessFlow = "QUICK" },
                        )
                        ModeCard(
                            selected = wirelessFlow == "FIRST",
                            title = "普通无线调试（首次配对）",
                            subtitle = "第一次使用时进入 Shizuku 配对，输入系统显示的六位配对码",
                            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                            onClick = { wirelessFlow = "FIRST" },
                        )
                        if (wirelessFlow == "QUICK") {
                            Text(
                                if (wirelessPaired) {
                                    "配对记录由 Shizuku 和 Android 系统保存。点下面按钮打开 Shizuku，直接点它的“Start”即可；本页面会自动检测服务、申请权限并连接，不会再次要求配对码。"
                                } else {
                                    "这是首次使用时也可选择的入口。完成一次配对后，后续重启只需在 Shizuku 中点“Start”，不必重新输入配对码。"
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(
                                onClick = {
                                    if (binderReady) requestOrBind() else openShizuku()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(if (binderReady) "检测服务并启动 Shell" else "打开 Shizuku 快捷启动") }
                        } else {
                            Text(
                                "操作步骤：打开 Shizuku → 点“Pairing” → 打开系统“无线调试”中的“使用配对码配对设备” → 输入 Shizuku 通知中的配对码 → 返回 Shizuku 点“Start”。配对成功后，后续无需再次配对。",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(onClick = { openShizuku() }, modifier = Modifier.fillMaxWidth()) {
                                Text("打开 Shizuku，开始首次配对")
                            }
                        }
                        Button(
                            onClick = { showWirelessPrompt = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("开启无线调试") }
                    }
                }

                ActivationMode.TERMINAL -> {
                    Text("终端激活", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "此入口面向 Android 10 及以下设备。只有已经具备 ADB Shell（UID 2000）或 Root（UID 0）权限的终端，才能执行 Shizuku 启动脚本。普通终端应用不能靠粘贴命令给自己提权。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.medium) {
                        Text("sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh", modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = {
                        val command = "sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh"
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("终端激活命令", command))
                        Toast.makeText(context, "命令已复制；请在已有 ADB Shell 或 Root 权限的终端执行", Toast.LENGTH_LONG).show()
                    }, modifier = Modifier.fillMaxWidth()) { Text("复制终端激活命令") }
                    OutlinedButton(onClick = { refreshStatus(); requestOrBind() }, modifier = Modifier.fillMaxWidth()) {
                        Text("已有授权，检测并连接 Shell")
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        Text("当前系统为 Android 11 或更高版本，请优先使用无线调试。", color = MaterialTheme.colorScheme.error)
                    }
                }

                ActivationMode.COMPUTER -> {
                    Text("电脑激活", style = MaterialTheme.typography.titleMedium)
                    ModeCard(
                        selected = computerFlow == "ANDROID11",
                        title = "Android 11 及以上",
                        subtitle = "电脑可通过 USB ADB 或已配对的无线 ADB 连接",
                        icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                        onClick = { computerFlow = "ANDROID11" },
                    )
                    ModeCard(
                        selected = computerFlow == "LEGACY",
                        title = "Android 10 及以下专用",
                        subtitle = "使用 USB 数据线连接电脑，不依赖手机无线调试",
                        icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                        onClick = { computerFlow = "LEGACY" },
                    )
                    val supportedChoice = if (computerFlow == "ANDROID11") {
                        android.os.Build.VERSION.SDK_INT >= 30
                    } else {
                        android.os.Build.VERSION.SDK_INT < 30
                    }
                    if (!supportedChoice) {
                        Text(
                            if (computerFlow == "ANDROID11") {
                                "当前设备低于 Android 11。请切换到 Android 10 及以下专用方式。"
                            } else {
                                "当前设备为 Android 11 或更高版本。请切换到 Android 11 及以上方式。"
                            },
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(
                            if (computerFlow == "ANDROID11") {
                                "在电脑上打开“咸鱼 Shell PC 助手”，连接本机（USB ADB 或无线 ADB），选择设备后点击“Android 11+ 一键激活”。"
                            } else {
                                "用 USB 数据线连接电脑，打开“咸鱼 Shell PC 助手”，允许手机上的 USB 调试授权，刷新设备列表并选择本机，然后点击“Android 10 及以下激活”。"
                            },
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("电脑端也可执行以下 Shizuku 官方启动命令：", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = MaterialTheme.shapes.medium,
                        ) {
                            Text(
                                ADB_START_COMMAND,
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Button(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("ADB 启动命令", ADB_START_COMMAND))
                                Toast.makeText(context, "ADB 启动命令已复制", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("复制电脑激活命令") }
                    }
                    Text(
                        "电脑启动成功后，本页面会自动检测 Shizuku。检测到服务后会申请本应用权限并连接，无需反复点击配对。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = {
                            refreshStatus()
                            requestOrBind()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("电脑已连接，立即检测并启动") }
                }

                ActivationMode.ROOT -> {
                    Text("Root 启动", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "设备必须已经 Root，并且已安装、至少初始化过一次 Shizuku。程序会验证 Root UID，再执行 Shizuku 的 Root 启动脚本。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = {
                            if (rootStarting) return@Button
                            rootStarting = true
                            scope.launch {
                                val output = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val shell = getRootShell()
                                        val uid = ShellUtils.fastCmd(shell, "id -u").trim()
                                        if (uid != "0") {
                                            "当前 Shell UID=$uid，不是 Root。请确认设备已 Root 并授予本应用 Root 权限。"
                                        } else {
                                            val exists = ShellUtils.fastCmd(shell, "[ -f $ROOT_START_SCRIPT ] && echo yes || echo no").trim()
                                            if (exists != "yes") {
                                                "没有找到 Shizuku Root 启动脚本 $ROOT_START_SCRIPT。请先安装并打开 Shizuku 一次，再返回重试。"
                                            } else {
                                                ShellUtils.fastCmd(shell, "sh $ROOT_START_SCRIPT 2>&1").ifBlank {
                                                    "Root 启动命令已执行，正在等待服务连接。"
                                                }
                                            }
                                        }
                                    }.getOrElse { "Root 启动失败：${it.message ?: it.javaClass.simpleName}" }
                                }
                                rootStarting = false
                                bindError = output
                                refreshStatus()
                                Toast.makeText(context, output, Toast.LENGTH_LONG).show()
                            }
                        },
                        enabled = !rootStarting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (rootStarting) "正在启动 Root 服务……" else "一键 Root 启动")
                    }
                    OutlinedButton(onClick = { openShizuku() }, modifier = Modifier.fillMaxWidth()) {
                        Text("打开 Shizuku（安装或初始化启动脚本）")
                    }
                    OutlinedButton(
                        onClick = { refreshStatus(); requestOrBind() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("服务已启动，连接 Shell") }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "连接成功后会向本应用申请 Shizuku 授权，并检查实际进程 UID。UID 2000 表示 ADB Shell，UID 0 表示 Root；其他 UID 不会被当作已激活。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            }
        }
    }
}

@Composable
private fun ActivationChoiceRow(
    title: String,
    selected: Boolean,
    expanded: Boolean?,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (selected) "●" else "○", color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(title, modifier = Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.titleMedium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        if (expanded != null) Text(if (expanded) "⌃" else "⌄", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActivationSubChoice(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 30.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (selected) "●" else "○", color = MaterialTheme.colorScheme.primary)
        Text(title, modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ModeCard(
    selected: Boolean,
    title: String,
    subtitle: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            icon()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
