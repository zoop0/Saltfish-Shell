package com.sukisu.nova.ui.screen.activation

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.adb.PairingCodeAccessibilityService
import com.sukisu.nova.R
import com.sukisu.nova.ui.util.rememberShellActivationActive

private enum class ActivationMethod(val titleRes: Int, val detailRes: Int) {
    WIRELESS(R.string.activation_wireless, R.string.activation_wireless_desc),
    NO_DEBUG(R.string.activation_no_debug, R.string.activation_no_debug_desc),
    TERMINAL(R.string.activation_terminal, R.string.activation_terminal_desc),
    PC_CODE(R.string.activation_pc_code, R.string.activation_pc_code_desc),
    PC_TOOL(R.string.activation_pc_tool, R.string.activation_pc_tool_desc),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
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
    var pairingError by remember { mutableStateOf<String?>(null) }
    var wirelessReminder by remember { mutableStateOf(false) }
    val savedPrefs = remember { context.getSharedPreferences(AdbPairingService.SAVED_PREFS, 0) }
    var savedConnection by remember {
        mutableStateOf(
            savedPrefs.getString("host", null)?.takeIf { it.isNotBlank() }?.let { host ->
                host to savedPrefs.getInt("port", -1)
            }?.takeIf { it.second in 1..65535 }
        )
    }
    LaunchedEffect(shellActive) {
        if (shellActive) {
            isConnecting = false
            pairingError = null
            wirelessReminder = false
            status = context.getString(R.string.activation_connected)
        } else if (status == context.getString(R.string.activation_connected)) {
            status = context.getString(R.string.activation_not_activated)
        }
    }
    var pairingPortInput by remember { mutableStateOf(pairingPrefs.getInt("found_port", -1).takeIf { it > 0 }?.toString().orEmpty()) }
    var pairingCodeInput by remember { mutableStateOf("") }
    var pairingInputError by remember { mutableStateOf<String?>(null) }
    var showPairingDialog by remember { mutableStateOf(pairingPrefs.getString("state", "idle") in setOf("searching", "found")) }
    var accessibilityEnabled by remember { mutableStateOf(PairingCodeAccessibilityService.isEnabled(context)) }
    var pendingOpenSettings by remember { mutableStateOf(true) }
    fun selectMethod(method: ActivationMethod) {
        selected = method
        if (method == ActivationMethod.WIRELESS && pairingState in setOf("searching", "found")) showPairingDialog = true
    }
    DisposableEffect(pairingPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { statePrefs, key ->
            if (key == "state") {
                pairingState = statePrefs.getString("state", "idle") ?: "idle"
                isConnecting = pairingState in setOf("searching", "found", "working", "connecting")
                if (pairingState in setOf("connected", "failed", "idle", "waiting_wireless")) isConnecting = false
                if (pairingState in setOf("searching", "found") && selected == ActivationMethod.WIRELESS) {
                    val discoveredPort = statePrefs.getInt("found_port", -1)
                    if (discoveredPort > 0) pairingPortInput = discoveredPort.toString()
                    if (pairingState == "found") {
                        pairingCodeInput = ""
                        pairingInputError = null
                    }
                    showPairingDialog = true
                } else if (pairingState !in setOf("searching", "found")) showPairingDialog = false
            }
            if (key == "result" || key == AdbPairingService.KEY_NEEDS_WIRELESS) {
                val activated = hasCurrentActivation()
                val needsWireless = statePrefs.getBoolean(AdbPairingService.KEY_NEEDS_WIRELESS, false)
                val currentPairingState = statePrefs.getString("state", pairingState) ?: pairingState
                pairingState = currentPairingState
                if (currentPairingState in setOf("connected", "success", "failed", "idle", "waiting_wireless")) isConnecting = false
                if (activated) {
                    status = context.getString(R.string.activation_connected)
                    pairingError = null
                    wirelessReminder = false
                } else {
                    status = context.getString(R.string.activation_not_activated)
                    if ((currentPairingState == "failed" || currentPairingState == "waiting_wireless") && needsWireless) {
                        pairingError = null
                        wirelessReminder = true
                    } else if (currentPairingState == "failed") {
                        pairingError = statePrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                    }
                }
                savedConnection = savedPrefs.getString("host", null)?.takeIf { it.isNotBlank() }?.let { it to savedPrefs.getInt("port", -1) }
                    ?.takeIf { it.second in 1..65535 }
            }
        }
        pairingPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pairingPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = PairingCodeAccessibilityService.isEnabled(context)
        pairingState = pairingPrefs.getString("state", "idle") ?: "idle"
        if (pairingState in setOf("searching", "found") && selected == ActivationMethod.WIRELESS) {
            val discoveredPort = pairingPrefs.getInt("found_port", -1)
            if (discoveredPort > 0) pairingPortInput = discoveredPort.toString()
            showPairingDialog = true
        }
        isConnecting = pairingState in setOf("searching", "found", "working", "connecting")
        if (pairingState == "waiting_wireless") wirelessReminder = true
        if (hasCurrentActivation()) {
            status = context.getString(R.string.activation_connected)
            pairingError = null
            wirelessReminder = false
        } else {
            status = context.getString(R.string.activation_not_activated)
            if (pairingState == "failed" || pairingState == "waiting_wireless") {
                if (pairingPrefs.getBoolean(AdbPairingService.KEY_NEEDS_WIRELESS, false)) {
                    pairingError = null
                    wirelessReminder = true
                } else {
                    pairingError = pairingPrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                }
            }
        }
        savedConnection = savedPrefs.getString("host", null)?.takeIf { it.isNotBlank() }?.let { it to savedPrefs.getInt("port", -1) }
            ?.takeIf { it.second in 1..65535 }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        // Notifications are optional now that the in-app pairing dialog is always
        // available; start pairing even if the user declined the prompt.
        if (startPairingService(context, reconnect = false)) {
            if (pendingOpenSettings) {
                openSelectedDebugSettings(context, selected)
            } else {
                showPairingDialog = true
            }
        } else {
            isConnecting = false
            status = "无法启动配对服务，请重试。"
        }
    }

    fun launchPairingFlow(openSettings: Boolean) {
        if (ShellActivation.isActive(context)) {
            // Never restart activation for an already verified Shell session.
            isConnecting = false
            showPairingDialog = false
            status = context.getString(R.string.activation_connected)
            return
        }
        pendingOpenSettings = openSettings
        pairingError = null
        pairingPrefs.edit().putBoolean("auto_capture_submitted", false).apply()
        val notificationPermissionMissing = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (notificationPermissionMissing) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (startPairingService(context, reconnect = false)) {
            if (openSettings) {
                openSelectedDebugSettings(context, selected)
            } else {
                showPairingDialog = true
            }
        } else {
            isConnecting = false
            status = "无法启动配对服务，请重试。"
        }
    }

    fun beginWirelessPairing() {
        launchPairingFlow(openSettings = true)
    }

    fun openManualPairingDialog() {
        pairingState = pairingPrefs.getString("state", "idle") ?: "idle"
        val discoveredPort = pairingPrefs.getInt("found_port", -1)
        if (discoveredPort > 0) pairingPortInput = discoveredPort.toString()
        if (pairingState in setOf("searching", "found")) {
            pairingError = null
            showPairingDialog = true
        } else {
            // Start a fresh pairing session without leaving the app; the dialog
            // accepts the port and six-digit code shown in Wireless debugging.
            launchPairingFlow(openSettings = false)
        }
    }

    val localNetworkPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            beginWirelessPairing()
        } else {
            isConnecting = false
            status = context.getString(R.string.pairing_local_network_required)
        }
    }

    if (showPairingDialog && pairingState in setOf("searching", "found") && selected == ActivationMethod.WIRELESS) {
        val discoveredHost = pairingPrefs.getString("found_host", null)?.takeIf { it.isNotBlank() } ?: "127.0.0.1"
        val parsedPort = pairingPortInput.toIntOrNull()
        AlertDialog(
            onDismissRequest = { showPairingDialog = false },
            title = {
                Text(
                    stringResource(
                        if (pairingState == "found") R.string.pairing_service_found_title
                        else R.string.pairing_enter_code
                    )
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("请输入 Android 系统“使用配对码配对设备”页面显示的六位配对码；端口通常会自动填入，也可以手动修改。")
                    OutlinedTextField(
                        value = pairingPortInput,
                        onValueChange = { pairingPortInput = it.filter(Char::isDigit).take(5); pairingInputError = null },
                        label = { Text(stringResource(R.string.pairing_port_label)) },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(onClick = {
                                pairingPortInput = clipboardDigits(context, 5, preferLastSegment = true)
                                pairingInputError = null
                            }) { Text("粘贴") }
                        },
                    )
                    OutlinedTextField(
                        value = pairingCodeInput,
                        onValueChange = { pairingCodeInput = it.filter(Char::isDigit).take(6); pairingInputError = null },
                        label = { Text(stringResource(R.string.pairing_input_hint)) },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(onClick = {
                                pairingCodeInput = clipboardDigits(context, 6)
                                pairingInputError = null
                            }) { Text("粘贴") }
                        },
                    )
                    pairingInputError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                Button(
                    enabled = pairingState in setOf("searching", "found") && parsedPort != null && parsedPort in 1..65535 && pairingCodeInput.length == 6,
                    onClick = {
                        if (pairingState !in setOf("searching", "found") || parsedPort == null || parsedPort !in 1..65535 || pairingCodeInput.length != 6) {
                            pairingInputError = context.getString(R.string.pairing_invalid_input)
                        } else {
                            val intent = AdbPairingService.replyIntent(context, discoveredHost, parsedPort!!, pairingCodeInput)
                            runCatching { ContextCompat.startForegroundService(context, intent) }
                                .onSuccess {
                                    showPairingDialog = false
                                    isConnecting = true
                                    status = context.getString(R.string.pairing_working_text)
                                }
                                .onFailure { pairingInputError = it.message ?: "配对失败，请检查配对码和端口后重试。" }
                        }
                    },
                ) { Text(stringResource(R.string.pairing_submit_code)) }
            },
            dismissButton = {
                TextButton(onClick = { showPairingDialog = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    if (wirelessReminder && !hasCurrentActivation()) {
        AlertDialog(
            onDismissRequest = { wirelessReminder = false },
            title = { Text("无线调试未打开") },
            text = { Text("检测到系统无线调试没有开启，后台无法自动连接。请先打开系统“无线调试”，再点击已保存的连接即可直接重连。") },
            confirmButton = {
                Button(onClick = {
                    wirelessReminder = false
                    openSelectedDebugSettings(context, ActivationMethod.WIRELESS)
                }) { Text("去打开无线调试") }
            },
            dismissButton = {
                TextButton(onClick = { wirelessReminder = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    } else pairingError?.let { message ->
        val pairedKey = context.getSharedPreferences("saltfish_adb_keys", 0).getBoolean("paired", false)
        if (pairedKey) {
            AlertDialog(
                onDismissRequest = { pairingError = null },
                title = { Text(stringResource(R.string.pairing_result_title)) },
                text = { Text(message) },
                confirmButton = {
                    Button(onClick = {
                        pairingError = null
                        isConnecting = true
                        openSelectedDebugSettings(context, ActivationMethod.WIRELESS)
                        startRepairService(context)
                    }) { Text("重新配对") }
                },
                dismissButton = {
                    TextButton(onClick = { pairingError = null }) { Text(stringResource(android.R.string.cancel)) }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = { pairingError = null },
                title = { Text(stringResource(R.string.pairing_result_title)) },
                text = { Text(message) },
                confirmButton = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                        TextButton(onClick = { pairingError = null }) { Text("OK") }
                    }
                },
            )
        }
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
                                    // Already activated: keep the verified session instead of
                                    // launching a fresh activation every click.
                                    isConnecting = false
                                    status = context.getString(R.string.activation_connected)
                                    return@Button
                                }
                                prefs.edit().putString("last_method", selected.name).apply()
                                isConnecting = true
                                pairingError = null
                                status = context.getString(if (selected == ActivationMethod.WIRELESS) R.string.activation_wait_pairing else R.string.activation_wait_auth)
                                when (selected) {
                                    ActivationMethod.WIRELESS -> {
                                        if (Build.VERSION.SDK_INT >= 37 &&
                                            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
                                        ) localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                                        else beginWirelessPairing()
                                    }
                                    ActivationMethod.NO_DEBUG -> {
                                        navigator.push(Route.NoDebugActivation)
                                        isConnecting = false
                                    }
                                    ActivationMethod.TERMINAL -> {
                                        // Full-screen terminal activation (Shizuku-like start / exit panel).
                                        navigator.push(Route.TerminalActivation)
                                        isConnecting = false
                                    }
                                    ActivationMethod.PC_CODE -> {
                                        // Never jump straight into Developer options from the chooser;
                                        // the guide page shows steps, permission status and commands.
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
                        if (wirelessAvailable) {
                            MethodRow(ActivationMethod.WIRELESS, selected) { selectMethod(it) }
                            MethodRow(ActivationMethod.NO_DEBUG, selected) { selectMethod(it) }
                        }
                        MethodRow(ActivationMethod.TERMINAL, selected) { selectMethod(it) }
                        Text(stringResource(R.string.activation_pc), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 12.dp, top = 8.dp))
                        MethodRow(ActivationMethod.PC_CODE, selected) { selectMethod(it) }
                        MethodRow(ActivationMethod.PC_TOOL, selected) { selectMethod(it) }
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
                        Text(stringResource(R.string.activation_wireless_title), fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(
                            stringResource(R.string.activation_wireless_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        if (pairingState == "found") {
                            Text(
                                "已发现配对服务：请返回 Saltfish Shell 输入六位配对码，或在通知栏的配对通知中输入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        savedConnection?.let { (host, port) ->
                            Surface(
                                onClick = {
                                    isConnecting = true
                                    pairingError = null
                                    wirelessReminder = false
                                    startPairingService(context, reconnect = true)
                                },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Rounded.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Column(Modifier.weight(1f)) {
                                        Text("已保存的连接 · 点击直接连接", fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface)
                                        Text("$host:$port · 仅保存最近一次", style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(onClick = { openManualPairingDialog() }) {
                                Text(stringResource(R.string.pairing_enter_code))
                            }
                            if (!accessibilityEnabled) {
                                TextButton(onClick = { openAccessibilitySettings(context) }) {
                                    Text("自动读取配对码")
                                }
                            }
                        }
                        Text(
                            if (accessibilityEnabled) "无障碍自动读取已开启：打开系统的“使用配对码配对设备”后会自动填入并提交。"
                            else "也可以开启无障碍自动读取配对码；未开启时可返回本页手动输入配对码和端口。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            } else {
                Text(stringResource(selected.detailRes), style = MaterialTheme.typography.bodySmall,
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
            Text(stringResource(method.titleRes), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(stringResource(method.detailRes), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


private fun openAccessibilitySettings(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
}

private fun startPairingService(context: android.content.Context, reconnect: Boolean = false): Boolean {
    val intent = if (reconnect) AdbPairingService.reconnectIntent(context) else AdbPairingService.startIntent(context)
    return runCatching {
        ContextCompat.startForegroundService(context, intent)
        true
    }.onFailure {
        android.util.Log.e("SaltfishPairing", "Unable to start ADB pairing service", it)
    }.getOrDefault(false)
}

private fun startRepairService(context: android.content.Context): Boolean {
    return runCatching {
        ContextCompat.startForegroundService(context, AdbPairingService.repairIntent(context))
        true
    }.onFailure {
        android.util.Log.e("SaltfishPairing", "Unable to start ADB repair service", it)
    }.getOrDefault(false)
}

private fun openDeveloperOptions(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}

private fun openSelectedDebugSettings(context: android.content.Context, method: ActivationMethod) {
    if (method == ActivationMethod.WIRELESS &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    ) {
        val wirelessIntent = Intent("android.settings.WIRELESS_DEBUGGING_SETTINGS")
        val openedWireless = runCatching {
            if (wirelessIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(wirelessIntent)
                true
            } else false
        }.getOrDefault(false)
        if (openedWireless) return
    }
    openDeveloperOptions(context)
}

/** Reads digits from the clipboard for Shizuku-style pairing paste buttons. */
private fun clipboardDigits(context: Context, limit: Int, preferLastSegment: Boolean = false): String {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
    val raw = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    val source = if (preferLastSegment && raw.contains(':')) raw.substringAfterLast(':') else raw
    return source.filter(Char::isDigit).take(limit)
}
