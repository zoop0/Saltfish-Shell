package com.sukisu.nova.ui.screen.activation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.ActivationIslandService
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.PairingCodeAccessibilityService

/**
 * "免调试激活": guided flow that opens system Wireless debugging, waits for the
 * pairing-code dialog and lets the Accessibility service read + submit the six
 * digit code automatically. A top "island" overlay (shown when overlay
 * permission is granted) walks through developer options -> wireless debugging
 * -> pairing code -> pairing -> success check animation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoDebugActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var accessibilityEnabled by remember { mutableStateOf(PairingCodeAccessibilityService.isEnabled(context)) }
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var notificationReady by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var started by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = PairingCodeAccessibilityService.isEnabled(context)
        overlayGranted = Settings.canDrawOverlays(context)
    }

    fun openWirelessSettings() {
        val devOptionsEnabled = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        }.getOrDefault(false)
        if (!devOptionsEnabled) {
            runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
            return
        }
        val wireless = Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
        runCatching {
            if (wireless.resolveActivity(context.packageManager) != null) context.startActivity(wireless)
            else context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }.onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    fun requestOverlayPermission() {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        }
    }

    fun launchNoDebug() {
        runCatching { ContextCompat.startForegroundService(context, ActivationIslandService.startIntent(context)) }
        val alreadyPaired = context.getSharedPreferences("saltfish_adb_keys", 0).getBoolean("paired", false)
        // Reuse an existing key: only an unpaired device needs a fresh pairing code.
        val serviceIntent = if (alreadyPaired) {
            AdbPairingService.reconnectIntent(context)
        } else {
            AdbPairingService.repairIntent(context)
        }
        runCatching { ContextCompat.startForegroundService(context, serviceIntent) }
        started = true
        openWirelessSettings()
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationReady = granted
        if (granted) launchNoDebug() else openWirelessSettings()
    }

    fun start() {
        if (!accessibilityEnabled) {
            runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            return
        }
        if (!overlayGranted) {
            requestOverlayPermission()
            return
        }
        if (!notificationReady) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchNoDebug()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("免调试激活", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.activation_back))
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "免调试激活",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Text(
                        "类似 Shizuku 增强版的无线调试自动激活：开启无障碍与顶部悬浮窗后，本页会引导你打开系统无线调试，顶部灵动岛会逐步提示，读取到配对码后自动完成配对与连接。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("步骤", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    listOf(
                        "1. 开启开发者选项（已开启会自动跳过这一步）。",
                        "2. 在顶部灵动岛引导下找到并打开“无线调试”。",
                        "3. 点击“使用配对码配对设备”，无障碍会自动读取六位配对码并提交。",
                        "4. 灵动岛显示“正在配对中…”，连接成功后收缩为方块并播放圆圈对勾动画。",
                    ).forEach { step ->
                        Text(step, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth().clickable {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                },
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("无障碍 · 自动读取配对码", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            if (accessibilityEnabled) "已授权：无需手动输入配对码" else "未授权：点击跳转系统无障碍页面开启 Saltfish Shell 自动读取配对码",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ActivationStatusCodePill(active = accessibilityEnabled, activeText = "已授权", inactiveText = "未授权")
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth().clickable { requestOverlayPermission() },
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("悬浮窗 · 顶部灵动岛引导", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            if (overlayGranted) "已授权：顶部会逐步显示激活引导与成功动画"
                            else "未授权：点击开启“显示在其他应用上层”，用于顶部灵动岛提示",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ActivationStatusCodePill(active = overlayGranted, activeText = "已授权", inactiveText = "未授权")
                }
            }

            if (started && !accessibilityEnabled) {
                Text(
                    "请先开启无障碍自动读取权限，再点击开始。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (started && accessibilityEnabled && !overlayGranted) {
                Text(
                    "请先开启悬浮窗权限，才能显示顶部灵动岛引导。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (started && accessibilityEnabled && overlayGranted) {
                Text(
                    "已发起免调试配对，顶部灵动岛会提示操作；若页面没有自动跳转，请点击下方按钮再次打开无线调试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Button(
                onClick = ::start,
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(
                    when {
                        !accessibilityEnabled -> "先开启无障碍权限"
                        !overlayGranted -> "开启悬浮窗权限（灵动岛）"
                        else -> "开始免调试激活"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            TextButton(onClick = { openWirelessSettings() }, modifier = Modifier.fillMaxWidth()) {
                Text("打开系统无线调试页面")
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}