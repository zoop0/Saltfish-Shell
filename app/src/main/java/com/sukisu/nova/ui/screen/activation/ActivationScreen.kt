package com.sukisu.nova.ui.screen.activation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.sukisu.nova.ui.MainActivity

private enum class ActivationMethod(val title: String, val detail: String) {
    WIRELESS("无线调试", "Android 11 及以上：使用系统无线调试配对码"),
    TERMINAL("终端调试", "Android 10 及以下或无线调试不可用时使用"),
    PC_CODE("电脑调试 · 代码调试", "通过电脑执行配对与连接命令"),
    PC_TOOL("电脑调试 · 工具调试", "使用电脑端工具建立连接"),
    ROOT("Root 连接", "仅适用于设备已具备并授权 Root 服务的情况"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("saltfish_activation", 0) }
    val wirelessAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val initialMethod = remember {
        runCatching { ActivationMethod.valueOf(prefs.getString("last_method", null) ?: "") }
            .getOrNull()
            ?.takeIf { it != ActivationMethod.WIRELESS || wirelessAvailable }
            ?: if (wirelessAvailable) ActivationMethod.WIRELESS else ActivationMethod.TERMINAL
    }
    var selected by remember { mutableStateOf(initialMethod) }
    var methodsExpanded by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("未激活") }
    var isConnecting by remember { mutableStateOf(false) }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) postPairingNotification(context)
        openSelectedDebugSettings(context, selected)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("请选择你的激活方式", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("设备名称：${Build.MODEL.ifBlank { "Android 设备" }}",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("连接状态", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(status, fontWeight = FontWeight.SemiBold,
                            color = if (status == "已连接") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                prefs.edit().putString("last_method", selected.name).apply()
                                isConnecting = true
                                status = if (selected == ActivationMethod.WIRELESS) "等待系统配对" else "等待授权连接"
                                if (selected == ActivationMethod.WIRELESS && Build.VERSION.SDK_INT >= 33 &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    if (selected == ActivationMethod.WIRELESS) postPairingNotification(context)
                                    openSelectedDebugSettings(context, selected)
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(if (isConnecting) "继续连接" else "开始连接") }
                        OutlinedButton(
                            onClick = {
                                isConnecting = false
                                status = "未激活"
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("断开连接") }
                    }
                    Text(
                        "连接成功后才会记录为已连接；仅打开系统设置或完成配对，不会被误判为 Shell 已激活。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { methodsExpanded = !methodsExpanded },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("选择调试方式", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Icon(if (methodsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (methodsExpanded) "收起" else "展开")
                    }
                    if (methodsExpanded) {
                        if (wirelessAvailable) {
                            MethodRow(ActivationMethod.WIRELESS, selected) { selected = it }
                        }
                        MethodRow(ActivationMethod.TERMINAL, selected) { selected = it }
                        Text("电脑调试", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 12.dp, top = 8.dp))
                        MethodRow(ActivationMethod.PC_CODE, selected) { selected = it }
                        MethodRow(ActivationMethod.PC_TOOL, selected) { selected = it }
                        MethodRow(ActivationMethod.ROOT, selected) { selected = it }
                    }
                }
            }

            if (selected == ActivationMethod.WIRELESS) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("无线调试配对", fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(
                            "点击“开始连接”后会发送“正在搜索配对码”通知并打开系统无线调试设置。请在系统页面选择“使用配对码配对设备”。当前版本尚未接入自动 mDNS 配对码发现与 ADB TLS 连接，不能自动显示“已找到配对码”。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            } else {
                Text(selected.detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun MethodRow(
    method: ActivationMethod,
    selected: ActivationMethod,
    onSelect: (ActivationMethod) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onSelect(method) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected == method, onClick = { onSelect(method) })
        Column(Modifier.weight(1f)) {
            Text(method.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(method.detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun postPairingNotification(context: android.content.Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val channelId = "saltfish_pairing"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        manager.createNotificationChannel(
            NotificationChannel(channelId, "无线调试配对", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }
    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    val pendingIntent = launchIntent?.let {
        PendingIntent.getActivity(context, 721, it, PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
    }
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        android.app.Notification.Builder(context, channelId)
    } else {
        @Suppress("DEPRECATION")
        android.app.Notification.Builder(context)
    }
    builder.setSmallIcon(android.R.drawable.stat_sys_warning)
        .setContentTitle("Saltfish Shell")
        .setContentText("正在搜索配对码，请打开系统无线调试并选择使用配对码配对")
        .setAutoCancel(true)
    if (pendingIntent != null) builder.setContentIntent(pendingIntent)
    runCatching { manager.notify(721, builder.build()) }
}

private fun openSelectedDebugSettings(context: android.content.Context, method: ActivationMethod) {
    val intent = when (method) {
        ActivationMethod.WIRELESS -> Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
        ActivationMethod.TERMINAL, ActivationMethod.PC_CODE, ActivationMethod.PC_TOOL, ActivationMethod.ROOT ->
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
    }
    runCatching { context.startActivity(intent) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}
