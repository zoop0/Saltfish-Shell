package com.sukisu.nova.ui.screen.shizuku

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShizukuShell
import com.sukisu.nova.adb.StellarCompatService
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShizukuActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bgPath = LocalBackgroundImagePath.current
    val bgPainter = if (bgPath.isNotBlank() && File(bgPath).isFile) {
        rememberAsyncImagePainter(
            ImageRequest.Builder(context).data(File(bgPath)).crossfade(true).build()
        )
    } else null

    var installed by remember { mutableStateOf(ShizukuShell.isManagerInstalled(context)) }
    var binderAlive by remember { mutableStateOf(ShizukuShell.pingBinder()) }
    var granted by remember { mutableStateOf(ShizukuShell.checkPermission()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var activeUid by remember { mutableIntStateOf(-1) }

    fun refresh() {
        installed = ShizukuShell.isManagerInstalled(context)
        binderAlive = ShizukuShell.pingBinder()
        granted = ShizukuShell.checkPermission()
        activeUid = if (AdbSessionManager.isShizukuBackend()) {
            context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE).getInt("shell_uid", 2000)
        } else -1
    }

    fun activate() {
        if (busy) return
        scope.launch {
            busy = true
            error = null
            status = "正在通过 Shizuku 执行真实 Shell 校验…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ShizukuShell.exec("id; echo __SF_MODEL__; getprop ro.product.model")
                }
            }
            val output = result.getOrNull().orEmpty()
            val uid = Regex("uid=(\\d+)").find(output)?.groupValues?.get(1)?.toIntOrNull()
            if (uid == 2000 || uid == 0) {
                AdbSessionManager.installShizukuSession()
                val prefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
                val bootCount = runCatching {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                }.getOrDefault(-1)
                prefs.edit()
                    .putBoolean("activated", true)
                    .putString("backend", "adb_shell")
                    .putString("transport", "shizuku")
                    .putInt("shell_uid", uid)
                    .putString("last_method", "SHIZUKU")
                    .apply()
                ShellUptime.start(prefs, bootCount)
                StellarCompatService.ensureRunningAsync(context.applicationContext)
                activeUid = uid
                status = "Shizuku 激活成功 · uid=$uid · 终端、授权应用与 Shell 功能已可用"
                Toast.makeText(context, "Shizuku 激活成功", Toast.LENGTH_SHORT).show()
            } else {
                status = "Shizuku 未返回可用 uid"
                error = result.exceptionOrNull()?.message
                    ?: "Shizuku 执行 id 返回 ${output.trim().take(120).ifBlank { "空" }}，未检测到 uid=2000/0"
            }
            busy = false
        }
    }

    val permissionListener = remember {
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 4201) {
                granted = grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (granted) {
                    status = "Shizuku 已授权，正在验证 Shell 通道…"
                    activate()
                } else {
                    error = "未授予 Shizuku 权限，请在 Shizuku 管理器中允许 Saltfish Shell"
                }
            }
        }
    }

    DisposableEffect(Unit) {
        ShizukuShell.addPermissionListener(permissionListener)
        onDispose { ShizukuShell.removePermissionListener(permissionListener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    Box(Modifier.fillMaxSize()) {
        bgPainter?.let { painter ->
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.25f)))
        }
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    title = { Text("使用 Shizuku 激活", fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                )
            },
        ) { insets ->
            Column(
                modifier = Modifier.fillMaxSize().padding(insets)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f)),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("已安装 Shizuku？直接复用它的 Shell", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "不再重复配对。只要 Shizuku 正在运行并授权本应用，就能直接激活终端、Shell 功能和已授权应用的命令能力；\n“授权应用”页仍会自动筛查清单里声明 Shizuku / Shell 的应用，无需手动全盘扫描。",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StatusLine("Shizuku 管理器", if (installed) "已安装" else "未安装")
                        StatusLine("Shizuku 服务", if (binderAlive) "运行中" else "未运行")
                        StatusLine("Shizuku 授权", if (granted) "已授权" else "未授权")
                        StatusLine(
                            "当前模式",
                            when {
                                activeUid == 0 -> "Shizuku · Root（UID 0）"
                                activeUid > 0 -> "Shizuku · Shell（UID $activeUid）"
                                else -> "尚未通过 Shizuku 激活"
                            },
                        )
                        if (busy) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(status.ifBlank { "处理中…" }, style = MaterialTheme.typography.bodySmall)
                            }
                        } else if (status.isNotBlank()) {
                            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }

                if (!installed) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.84f)),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("未检测到 Shizuku", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("请先安装并启动 Shizuku（可用无线调试或 Root 启动），再回到这里授权。也可以继续使用主应用的咸鱼 ADB 插件无线调试。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }

                if (!binderAlive) {
                    Text(
                        "Shizuku 服务未运行：请先打开 Shizuku 并点击“启动”完成激活。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { openShizukuManager(context) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("打开 Shizuku") }
                    OutlinedButton(
                        onClick = { refresh() },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("刷新状态") }
                }

                Button(
                    onClick = {
                        if (!ShizukuShell.pingBinder()) {
                            error = "Shizuku 服务未运行，请先打开 Shizuku 并启动服务"
                            refresh()
                        } else if (!ShizukuShell.checkPermission()) {
                            status = "正在请求 Shizuku 授权…"
                            error = null
                            ShizukuShell.requestPermission()
                        } else {
                            activate()
                        }
                    },
                    enabled = !busy && installed,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                ) {
                    Text(
                        when {
                            !installed -> "请先安装 Shizuku"
                            !binderAlive -> "启动 Shizuku 后授权"
                            !granted -> "授权并激活"
                            else -> "使用 Shizuku 激活 Shell"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }

                Text(
                    "也可以前往开发者选项开启无线调试，返回主应用「请选择你的激活方式」使用 Stellar 无线调试配对。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontWeight = FontWeight.SemiBold)
    }
}

private fun openShizukuManager(context: Context) {
    val launch = context.packageManager.getLaunchIntentForPackage(ShizukuShell.MANAGER_PACKAGE)
    if (launch != null) {
        runCatching { context.startActivity(launch) }
        return
    }
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.parse("package:${ShizukuShell.MANAGER_PACKAGE}"))
        )
    }
}
