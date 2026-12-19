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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Security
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

private enum class ActivationMode { WIRELESS, COMPUTER, ROOT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(ActivationMode.WIRELESS.name) }
    var serviceUid by remember { mutableIntStateOf(-1) }
    var binderReady by remember { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(false) }
    var binding by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf("") }
    var rootStarting by remember { mutableStateOf(false) }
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
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("启动咸鱼 Shell") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
                            binderReady && permissionGranted -> "服务已就绪，点击启动以连接 Shell。"
                            binderReady -> "已检测到 Shizuku，请授予本应用权限。"
                            else -> "选择一种激活方式。启动后会验证服务 UID，并请求本应用授权。"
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
                    "Android 11 及以上，无需连接电脑"
                } else {
                    "当前 Android 版本不支持无线调试激活"
                },
                icon = { Icon(Icons.Default.Router, contentDescription = null) },
                onClick = { mode = ActivationMode.WIRELESS.name },
            )
            ModeCard(
                selected = selectedMode == ActivationMode.COMPUTER,
                title = "连接电脑",
                subtitle = if (android.os.Build.VERSION.SDK_INT >= 30) {
                    "Android 11 及以上可用无线 ADB 或 USB"
                } else {
                    "Android 10 及以下使用 USB ADB"
                },
                icon = { Icon(Icons.Default.Computer, contentDescription = null) },
                onClick = { mode = ActivationMode.COMPUTER.name },
            )
            ModeCard(
                selected = selectedMode == ActivationMode.ROOT,
                title = "Root 启动",
                subtitle = "设备已取得 Root 权限时使用",
                icon = { Icon(Icons.Default.Security, contentDescription = null) },
                onClick = { mode = ActivationMode.ROOT.name },
            )

            when (selectedMode) {
                ActivationMode.WIRELESS -> {
                    Text("无线调试启动", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "首次使用需要在 Shizuku 中完成一次配对。配对记录保留后，后续无需重复配对；设备重启后仍需重新启动服务。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { requestOrBind() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("已配对快捷启动 / 连接") }
                    OutlinedButton(onClick = { openShizuku() }, modifier = Modifier.fillMaxWidth()) {
                        Text("首次配对：打开 Shizuku")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("打开系统开发者 / 无线调试设置") }
                }

                ActivationMode.COMPUTER -> {
                    Text("通过电脑启动", style = MaterialTheme.typography.titleMedium)
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        Text("Android 11 及以上：手机与电脑可通过 USB ADB 或同一局域网的无线 ADB 连接。")
                    } else {
                        Text("Android 10 及以下：请使用 USB 数据线连接电脑，并在手机上允许 USB 调试授权。")
                    }
                    Text("在电脑终端执行以下命令：", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Text(ADB_START_COMMAND, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = { openShizuku() }, modifier = Modifier.fillMaxWidth()) {
                        Text("检查 / 安装 Shizuku 配套服务")
                    }
                    Button(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("ADB 启动命令", ADB_START_COMMAND))
                            Toast.makeText(context, "ADB 命令已复制", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("复制电脑启动命令") }
                    OutlinedButton(
                        onClick = { refreshStatus(); requestOrBind() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("连接完成，检查并启动") }
                }

                ActivationMode.ROOT -> {
                    Text("Root 启动", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "设备需要已经 Root，并且已安装、至少打开过一次 Shizuku。程序会检查 Root UID，再调用 Shizuku 官方启动脚本；启动后自动申请本应用权限并连接。",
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
                                            val script = "/sdcard/Android/data/moe.shizuku.privileged.api/start.sh"
                                            val exists = ShellUtils.fastCmd(shell, "[ -f $script ] && echo yes || echo no").trim()
                                            if (exists != "yes") {
                                                "没有找到 Shizuku 启动脚本。请先安装并打开 Shizuku 一次，再返回重试。"
                                            } else {
                                                ShellUtils.fastCmd(shell, "sh $script 2>&1").ifBlank { "启动命令已执行，请等待服务连接。" }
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
                    OutlinedButton(onClick = { refreshStatus(); requestOrBind() }, modifier = Modifier.fillMaxWidth()) {
                        Text("服务已启动，连接 Shell")
                    }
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
