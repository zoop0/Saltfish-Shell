package com.sukisu.nova.ui.screen.activation

import android.Manifest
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
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.PairingCodeAccessibilityService
import com.sukisu.nova.ui.screen.activation.ActivationStatusCodePill

/**
 * "免调试激活": guided flow that opens system Wireless debugging, waits for the
 * pairing-code dialog and lets the Accessibility service read + submit the six
 * digit code automatically.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoDebugActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var accessibilityEnabled by remember { mutableStateOf(PairingCodeAccessibilityService.isEnabled(context)) }
    var notificationReady by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var started by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = PairingCodeAccessibilityService.isEnabled(context)
    }

    fun openWirelessSettings() {
        val wireless = Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
        runCatching {
            if (wireless.resolveActivity(context.packageManager) != null) context.startActivity(wireless)
            else context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        }.onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
    }

    fun launchNoDebug() {
        runCatching { ContextCompat.startForegroundService(context, AdbPairingService.repairIntent(context)) }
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
        if (!notificationReady) {
            notificationLauncher@ notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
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
                        "不用手动输入配对码：开启无障碍后，本页会引导你打开系统无线调试，并自动读取配对码完成配对与连接。",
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
                        "1. 开启开发者选项与系统“无线调试”（需已连接 Wi-Fi）。",
                        "2. 在本页开启“无障碍自动读取配对码”权限。",
                        "3. 点击下方“开始免调试激活”，自动跳转到系统无线调试页面。",
                        "4. 点击“使用配对码配对设备”，弹出配对码页面后会自动读取并提交，无需手动输入。",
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
                        Text("需要的权限", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("无障碍 · 自动读取配对码", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (accessibilityEnabled) "已授权：无需手动输入配对码" else "未授权：点击跳转系统无障碍页面开启 Saltfish Shell 自动读取配对码",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ActivationStatusCodePill(active = accessibilityEnabled, activeText = "已授权", inactiveText = "未授权")
                }
            }

            if (started && !accessibilityEnabled) {
                Text(
                    "请先开启无障碍自动读取权限，再点击开始。",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (started && accessibilityEnabled) {
                Text(
                    "已发起免调试配对，正在等待系统配对码页面出现；若页面没有自动跳转，请点击下方按钮再次打开无线调试。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Button(
                onClick = ::start,
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text(
                    if (!accessibilityEnabled) "先开启无障碍权限" else "开始免调试激活",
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
