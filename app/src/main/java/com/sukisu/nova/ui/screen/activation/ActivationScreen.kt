package com.sukisu.nova.ui.screen.activation

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.ShellUptime
import com.sukisu.nova.adbplugin.AdbPluginManager
import com.sukisu.nova.ui.util.LocaleHelper
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.RootAccess
import com.sukisu.nova.adb.RootActivation
import com.sukisu.nova.adb.RootProbeResult
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.adb.ShellMode
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.util.rememberShellActivationActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ActivationMethod(val titleRes: Int, val detailRes: Int) {
    WIRELESS(R.string.activation_wireless, R.string.activation_wireless_desc),
    TCP_DIRECT(R.string.activation_tcp_direct, R.string.activation_tcp_direct_desc),
    ROOT_DEBUG(R.string.activation_root_debug, R.string.activation_root_debug_desc),
    NO_DEBUG(R.string.activation_no_debug, R.string.activation_no_debug_desc),
    PC_CODE(R.string.activation_pc_code, R.string.activation_pc_code_desc),
    PC_TOOL(R.string.activation_pc_tool, R.string.activation_pc_tool_desc),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ActivationScreen(onBack: () -> Unit, onFinished: () -> Unit = onBack) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val prefs = remember { context.getSharedPreferences("saltfish_activation", 0) }
    val legacyTcpOnly = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
    val wirelessAvailable = !legacyTcpOnly
    val initialMethod = remember {
        val last = runCatching { ActivationMethod.valueOf(prefs.getString("last_method", null) ?: "") }.getOrNull()
        val allowed = if (legacyTcpOnly) {
            last != null && last in setOf(
                ActivationMethod.TCP_DIRECT,
                ActivationMethod.ROOT_DEBUG,
                ActivationMethod.PC_CODE,
                ActivationMethod.PC_TOOL,
            )
        } else {
            last != null
        }
        if (allowed) last!! else if (legacyTcpOnly) ActivationMethod.TCP_DIRECT else ActivationMethod.WIRELESS
    }
    var selected by remember { mutableStateOf(initialMethod) }
    var methodsExpanded by remember { mutableStateOf(true) }
    val shellActive = rememberShellActivationActive()
    fun hasCurrentActivation(): Boolean = ShellActivation.isActive(context)
    var status by remember {
        mutableStateOf(
            if (hasCurrentActivation()) context.getString(R.string.activation_connected)
            else context.getString(R.string.activation_not_activated)
        )
    }
    var isConnecting by remember { mutableStateOf(false) }
    val pairingPrefs = remember { context.getSharedPreferences(AdbPairingService.PREFS, 0) }
    var pairingState by remember { mutableStateOf(pairingPrefs.getString("state", "idle") ?: "idle") }
    var pairingMessage by remember { mutableStateOf(pairingPrefs.getString("result", "").orEmpty()) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var tcpHostInput by remember {
        mutableStateOf(
            pairingPrefs.getString(AdbPairingService.KEY_TCP_HOST, null)?.takeIf { it.isNotBlank() }
                ?: AdbPairingService.DEFAULT_TCP_HOST,
        )
    }
    var tcpPortInput by remember {
        mutableStateOf(
            pairingPrefs.getInt(AdbPairingService.KEY_TCP_PORT, AdbPairingService.DEFAULT_TCP_PORT).toString(),
        )
    }
    val scope = rememberCoroutineScope()
    var rootProbe by remember { mutableStateOf<RootProbeResult?>(null) }
    var rootScanning by remember { mutableStateOf(false) }
    var pluginDialogVisible by remember { mutableStateOf(false) }
    var pluginDialogError by remember { mutableStateOf<String?>(null) }
    var pluginDownloadText by remember { mutableStateOf("") }
    var pluginInstalling by remember { mutableStateOf(false) }
    var pendingWirelessLaunch by remember { mutableStateOf(false) }
    var awaitingPluginInstall by remember { mutableStateOf(false) }

    fun finalizePluginActivation(host: String, port: Int, uid: Int, model: String) {
        scope.launch {
            withContext(Dispatchers.IO) {
                val activationPrefs = context.getSharedPreferences(ShellUptime.PREFS, Context.MODE_PRIVATE)
                val bootCount = runCatching {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                }.getOrDefault(-1)
                prefs.edit().putString("last_method", ActivationMethod.WIRELESS.name).apply()
                activationPrefs.edit()
                    .putBoolean("activated", true)
                    .putString("backend", "adb_shell")
                    .putInt("shell_uid", 2000)
                    .putString("last_method", "WIRELESS")
                    .putString("last_plugin_host", host)
                    .putInt("last_plugin_port", port)
                    .putString("last_device_model", model)
                    .apply()
                ShellUptime.start(activationPrefs, bootCount)
                context.getSharedPreferences(AdbPairingService.PREFS, Context.MODE_PRIVATE).edit()
                    .putString("state", "connected")
                    .putString("result", context.getString(R.string.activation_connected))
                    .putBoolean(AdbPairingService.KEY_NEEDS_WIRELESS, false)
                    .apply()
                runCatching { ContextCompat.startForegroundService(context, AdbPairingService.holdIntent(context)) }
                runCatching { AdbSessionManager.installPluginSession() }
                // 立即绑定插件 Service，避免配对页退出后插件进程被回收导致 ADB 连接丢失。
                runCatching { AdbPluginManager.ensureBoundSync(9000L) }
            }
            status = context.getString(R.string.activation_connected)
            isConnecting = false
            pairingError = null
            Toast.makeText(context, R.string.activation_plugin_success_toast, Toast.LENGTH_SHORT).show()
            // 配对成功并完成插件侧保活后，再为 Saltfish Shell 本身申请关闭后台耗电管理，
            // 避免主应用进程被系统清理后连带丢失 Shell 会话。
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm?.isIgnoringBatteryOptimizations(context.packageName) != true) {
                    val direct = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (direct.resolveActivity(context.packageManager) != null) {
                        context.startActivity(direct)
                    } else {
                        context.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
            onFinished()
        }
    }

    val pluginLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val host = data?.getStringExtra("host")?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
            val port = data?.getIntExtra("port", -1) ?: -1
            val uid = data?.getIntExtra("uid", 2000) ?: 2000
            val model = data?.getStringExtra("model").orEmpty().ifBlank { Build.MODEL }
            finalizePluginActivation(host, port, uid, model)
        } else {
            isConnecting = false
            status = if (hasCurrentActivation()) context.getString(R.string.activation_connected) else context.getString(R.string.activation_not_activated)
        }
    }

    fun launchPluginStartup() {
        val errorCode = AdbPluginManager.quickCompatibilityError()
        if (errorCode != 0) {
            pendingWirelessLaunch = true
            pluginDialogError = when (errorCode) {
                1001 -> context.getString(R.string.activation_plugin_need_install)
                1002 -> context.getString(R.string.activation_plugin_need_update)
                else -> context.getString(R.string.activation_plugin_unavailable, errorCode)
            }
            pluginDownloadText = ""
            pluginDialogVisible = true
            return
        }
        isConnecting = true
        status = context.getString(R.string.activation_wait_auth)
        val intent = Intent().setClassName(
            AdbPluginManager.PLUGIN_PACKAGE,
            "com.sukisu.nova.adbplugin.AdbStartupActivity",
        ).apply {
            putExtra("locale", LocaleHelper.getCurrentLanguage(context))
        }
        runCatching { pluginLauncher.launch(intent) }.onFailure { error ->
            isConnecting = false
            status = context.getString(R.string.activation_not_activated)
            pluginDialogError = context.getString(R.string.activation_plugin_open_failed, error.message ?: "unknown")
            pluginDialogVisible = true
        }
    }

    LaunchedEffect(selected) {
        if (selected == ActivationMethod.ROOT_DEBUG && rootProbe == null) {
            rootScanning = true
            rootProbe = withContext(Dispatchers.IO) { RootAccess.probe(force = false) }
            rootScanning = false
        }
    }

    fun activateRootDebug() {
        if (rootScanning || isConnecting) return
        pairingError = null
        isConnecting = true
        rootScanning = true
        status = "正在扫描 Root…"
        prefs.edit().putString("last_method", ActivationMethod.ROOT_DEBUG.name).apply()
        scope.launch {
            val result = RootActivation.activate(context)
            rootProbe = withContext(Dispatchers.IO) { RootAccess.probe(force = false) }
            rootScanning = false
            isConnecting = false
            if (result.isSuccess) {
                status = context.getString(R.string.activation_connected)
            } else {
                pairingError = result.exceptionOrNull()?.message ?: "Root 调试失败：未取得真实 Root 权限"
                status = context.getString(R.string.activation_not_activated)
            }
        }
    }

    fun applyPairingState(currentState: String, resultText: String? = null) {
        pairingState = currentState
        pairingMessage = resultText ?: pairingPrefs.getString("result", "").orEmpty()
        isConnecting = currentState in setOf("searching", "found", "working", "connecting")
    }

    LaunchedEffect(shellActive) {
        if (shellActive) {
            isConnecting = false
            pairingError = null
                status = context.getString(R.string.activation_connected)
        } else if (status == context.getString(R.string.activation_connected)) {
            status = context.getString(R.string.activation_not_activated)
        }
    }

    DisposableEffect(pairingPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { statePrefs, key ->
            if (key == "state" || key == "result" || key == AdbPairingService.KEY_NEEDS_WIRELESS) {
                val currentState = statePrefs.getString("state", "idle") ?: "idle"
                applyPairingState(currentState)
                val activated = hasCurrentActivation()
                if (activated) {
                    status = context.getString(R.string.activation_connected)
                    pairingError = null
                } else {
                    status = context.getString(R.string.activation_not_activated)
                    if (selected == ActivationMethod.TCP_DIRECT) {
                        pairingError = null
                        status = if (currentState in setOf("connecting", "working")) {
                            context.getString(R.string.activation_wait_auth)
                        } else {
                            context.getString(R.string.activation_not_activated)
                        }
                    }
                }
            }
        }
        pairingPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pairingPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (awaitingPluginInstall && AdbPluginManager.quickCompatibilityError() == 0) {
            awaitingPluginInstall = false
            if (pendingWirelessLaunch) {
                pendingWirelessLaunch = false
                launchPluginStartup()
            }
        }
        applyPairingState(pairingPrefs.getString("state", "idle") ?: "idle")
        if (hasCurrentActivation()) {
            status = context.getString(R.string.activation_connected)
            pairingError = null
        } else {
            status = context.getString(R.string.activation_not_activated)
            if (selected == ActivationMethod.TCP_DIRECT) {
                pairingError = null
                if (pairingState in setOf("connecting", "working")) {
                    status = context.getString(R.string.activation_wait_auth)
                }
            }
        }
    }

    fun connectTcpDirect() {
        val host = tcpHostInput.trim().ifBlank { AdbPairingService.DEFAULT_TCP_HOST }
        val port = tcpPortInput.toIntOrNull()
        if (port == null || port !in 1..65535) {
            status = context.getString(R.string.pairing_invalid_input)
            return
        }
        pairingError = null
        isConnecting = true
        status = context.getString(R.string.activation_wait_auth)
        val started = runCatching {
            ContextCompat.startForegroundService(
                context,
                AdbPairingService.tcpConnectIntent(context, host, port),
            )
            true
        }.getOrDefault(false)
        if (!started) {
            isConnecting = false
            status = "无法启动 TCP 连接服务，请重试。"
        }
    }

    if (pluginDialogVisible && pluginDialogError != null) {
        AlertDialog(
            onDismissRequest = { if (!pluginInstalling) pluginDialogVisible = false },
            title = { Text(stringResource(R.string.activation_plugin_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(pluginDialogError.orEmpty(), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.activation_plugin_dialog_body))
                    if (pluginInstalling) {
                        Text(pluginDownloadText.ifBlank { stringResource(R.string.activation_plugin_downloading) }, style = MaterialTheme.typography.bodySmall)
                    } else if (pluginDownloadText.isNotBlank()) {
                        Text(pluginDownloadText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                if (pluginInstalling) {
                    TextButton(onClick = {}, enabled = false) { Text(pluginDownloadText.ifBlank { stringResource(R.string.activation_plugin_downloading_short) }) }
                } else if (pluginDownloadText.isBlank()) {
                    TextButton(onClick = {
                        pluginInstalling = true
                        pluginDialogError = null
                        pluginDownloadText = context.getString(R.string.activation_plugin_downloading)
                        scope.launch {
                            val result = AdbPluginManager.downloadAndInstallPlugin { done, total ->
                                val percent = if (total > 0) ((done * 100) / total).coerceIn(0, 100) else 0
                                pluginDownloadText = context.getString(R.string.activation_plugin_downloading_percent, percent)
                            }
                            if (result.isSuccess) {
                                awaitingPluginInstall = true
                                pluginInstalling = false
                                pluginDownloadText = context.getString(R.string.activation_plugin_installed_tip)
                                Toast.makeText(context, R.string.activation_plugin_installer_toast, Toast.LENGTH_LONG).show()
                            } else {
                                pluginInstalling = false
                                pluginDownloadText = context.getString(R.string.activation_plugin_install_failed_body, result.exceptionOrNull()?.message ?: "unknown")
                                pluginDialogError = context.getString(R.string.activation_plugin_install_failed_title)
                            }
                        }
                    }) { Text(stringResource(R.string.activation_plugin_install_button)) }
                } else {
                    TextButton(onClick = {
                        pluginDialogVisible = false
                        pluginDownloadText = ""
                    }) { Text(stringResource(R.string.activation_plugin_close)) }
                }
            },
            dismissButton = {
                if (!pluginInstalling) {
                    TextButton(onClick = { pluginDialogVisible = false }) { Text(stringResource(R.string.activation_plugin_cancel)) }
                }
            },
        )
    }

    if (selected == ActivationMethod.ROOT_DEBUG && pairingError != null) {
        AlertDialog(
            onDismissRequest = { pairingError = null },
            title = { Text(stringResource(R.string.pairing_result_title)) },
            text = { Text(pairingError.orEmpty()) },
            confirmButton = {
                TextButton(onClick = { pairingError = null }) { Text("OK") }
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.activation_title), fontWeight = FontWeight.SemiBold) },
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
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.activation_device, Build.MODEL.ifBlank { context.getString(R.string.activation_android_device) }),
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.activation_connection_status), modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(status, fontWeight = FontWeight.SemiBold,
                            color = if (status == context.getString(R.string.activation_connected)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (ShellActivation.isActive(context)) {
                                    isConnecting = false
                                    status = context.getString(R.string.activation_connected)
                                    return@Button
                                }
                                prefs.edit().putString("last_method", selected.name).apply()
                                if (selected == ActivationMethod.WIRELESS) {
                                    // 整个无线调试启动页位于咸鱼 ADB 服务插件内。
                                    launchPluginStartup()
                                    return@Button
                                }
                                isConnecting = true
                                pairingError = null
                                status = context.getString(R.string.activation_wait_auth)
                                when (selected) {
                                    ActivationMethod.WIRELESS -> Unit
                                    ActivationMethod.TCP_DIRECT -> {
                                        connectTcpDirect()
                                    }
                                    ActivationMethod.ROOT_DEBUG -> {
                                        activateRootDebug()
                                    }
                                    ActivationMethod.NO_DEBUG -> {
                                        navigator.push(Route.NoDebugActivation)
                                        isConnecting = false
                                    }
                                    ActivationMethod.PC_CODE -> {
                                        navigator.push(Route.PcCodeGuide)
                                        isConnecting = false
                                    }
                                    ActivationMethod.PC_TOOL -> {
                                        navigator.push(Route.PcToolGuide)
                                        isConnecting = false
                                    }
                                }
                            },
                            enabled = !shellActive,
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(
                            when {
                                shellActive -> R.string.activation_connected
                                isConnecting -> R.string.activation_continue
                                else -> R.string.activation_start
                            }
                        )) }
                        OutlinedButton(
                            onClick = {
                                isConnecting = false
                                context.startService(AdbPairingService.disconnectIntent(context))
                                status = context.getString(R.string.activation_not_activated)
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.activation_disconnect)) }
                    }
                    Text(
                        stringResource(R.string.activation_safety),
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
                        Text(stringResource(R.string.activation_select_method), modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Icon(if (methodsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = stringResource(if (methodsExpanded) R.string.activation_collapse else R.string.activation_expand))
                    }
                    if (methodsExpanded) {
                        MethodSectionHeader("无线调试 · 手机端")
                        if (wirelessAvailable) {
                            MethodRow(ActivationMethod.WIRELESS, selected) { method ->
                                prefs.edit().putString("last_method", method.name).apply()
                                if (method == ActivationMethod.WIRELESS) launchPluginStartup()
                                else selected = method
                            }
                            MethodRow(ActivationMethod.NO_DEBUG, selected) { selected = it }
                            MethodRow(ActivationMethod.TCP_DIRECT, selected) { selected = it }
                        } else {
                            MethodRow(ActivationMethod.TCP_DIRECT, selected) { selected = it }
                        }
                        MethodSectionHeader("Root · 本机")
                        MethodRow(ActivationMethod.ROOT_DEBUG, selected) { selected = it }
                        MethodSectionHeader(stringResource(R.string.activation_pc))
                        MethodRow(ActivationMethod.PC_CODE, selected) { selected = it }
                        MethodRow(ActivationMethod.PC_TOOL, selected) { selected = it }
                    }
                }
            }

            if (selected == ActivationMethod.TCP_DIRECT) {
                TcpDirectAdbPanel(
                    host = tcpHostInput,
                    port = tcpPortInput,
                    onHostChange = { tcpHostInput = it },
                    onPortChange = { tcpPortInput = it.filter(Char::isDigit).take(5) },
                    shellActive = shellActive,
                    pairingState = pairingState,
                    pairingMessage = pairingMessage,
                    onConnect = { connectTcpDirect() },
                    onDisconnect = {
                        isConnecting = false
                        runCatching { context.startService(AdbPairingService.disconnectIntent(context)) }
                        status = context.getString(R.string.activation_not_activated)
                    },
                )
            } else if (selected == ActivationMethod.ROOT_DEBUG) {
                RootDebugPanel(
                    probe = rootProbe,
                    scanning = rootScanning || isConnecting,
                    currentActive = shellActive,
                    onActivate = { activateRootDebug() },
                )
            } else if (selected == ActivationMethod.WIRELESS) {
                WirelessEntryPanel(
                    isConnected = shellActive,
                    onOpenStartup = { launchPluginStartup() },
                    onDisconnect = {
                        isConnecting = false
                        runCatching { context.startService(AdbPairingService.disconnectIntent(context)) }
                        status = context.getString(R.string.activation_not_activated)
                    },
                )
            } else {
                Text(stringResource(selected.detailRes), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun RootDebugPanel(
    probe: RootProbeResult?,
    scanning: Boolean,
    currentActive: Boolean,
    onActivate: () -> Unit,
) {
    val context = LocalContext.current
    val currentMode = if (currentActive) {
        when (context.getSharedPreferences("saltfish_activation", 0).getString("backend", "adb_shell")) {
            "root" -> ShellMode.ROOT
            "jailbreak" -> ShellMode.JAILBREAK
            else -> ShellMode.ADB
        }
    } else {
        ShellMode.ADB
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Root 调试", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "真实执行 su 扫描本机 Root，并自动识别成三种模式：\n" +
                        "· ADB：仅无线调试 / ADB Shell 权限\n" +
                        "· Root：永久 Root（Magisk / KernelSU / APatch 等）\n" +
                        "· 越狱模式：临时 Root（例如通过无线调试取得的临时提权）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            when {
                                scanning -> "正在扫描 Root…"
                                probe == null -> "尚未扫描"
                                else -> "当前扫描：${probe.mode.label}"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            probe?.summary ?: "点击下方按钮扫描 Root 状态；未取得 Root 时会如实提示，不会伪报成功。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (currentActive) {
                            Text(
                                "当前 Shell 已激活，模式标识：${currentMode.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Button(onClick = onActivate, enabled = !scanning, modifier = Modifier.fillMaxWidth()) {
                    if (scanning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(8.dp))
                    }
                    Text(
                        when {
                            scanning -> "正在扫描 Root…"
                            currentActive -> "重新扫描并切换 Root 模式"
                            else -> "扫描并使用 Root 启动"
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TcpDirectAdbPanel(
    host: String,
    port: String,
    onHostChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    shellActive: Boolean,
    pairingState: String,
    pairingMessage: String,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val busy = pairingState in setOf("connecting", "working") && !shellActive
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.adb_tcp_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    stringResource(R.string.adb_tcp_steps),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = onHostChange,
                        label = { Text(stringResource(R.string.adb_tcp_host_label)) },
                        singleLine = true,
                        enabled = !busy && !shellActive,
                        modifier = Modifier.weight(1.4f),
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = onPortChange,
                        label = { Text(stringResource(R.string.adb_tcp_port_label)) },
                        singleLine = true,
                        enabled = !busy && !shellActive,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (shellActive) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Text(
                            stringResource(R.string.adb_tcp_connected),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = onDisconnect) { Text(stringResource(R.string.adb_tcp_disconnect)) }
                    }
                } else {
                    Button(onClick = onConnect, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.size(8.dp))
                        }
                        Text(
                            stringResource(
                                when {
                                    busy -> R.string.activation_continue
                                    pairingState == "failed" -> R.string.adb_tcp_retry
                                    else -> R.string.adb_tcp_connect_button
                                }
                            ),
                        )
                    }
                }
                if (busy) {
                    Text(
                        pairingMessage.ifBlank { stringResource(R.string.adb_tcp_waiting_auth) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (pairingState == "failed" && !shellActive && pairingMessage.isNotBlank()) {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(pairingMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                            Text(
                                stringResource(R.string.adb_tcp_failed_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WirelessEntryPanel(
    isConnected: Boolean,
    onOpenStartup: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text("无线调试", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (isConnected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Text(
                        if (isConnected) "工作中" else "未连接",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isConnected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                if (isConnected) {
                    "Shell 已激活并保持连接。需要重新启动时可再次进入无线调试启动页。"
                } else {
                    "点击进入「无线调试启动」页，按步骤检测端口、配对、连接、验证并启动服务。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onOpenStartup, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text("打开无线调试启动页")
                }
                if (isConnected) {
                    OutlinedButton(onClick = onDisconnect) { Text("断开") }
                }
            }
        }
    }
}

@Composable
private fun MethodSectionHeader(title: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        modifier = Modifier.padding(top = 6.dp),
    ) {
        Text(
            title,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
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
            Text(stringResource(method.titleRes), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(stringResource(method.detailRes), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
