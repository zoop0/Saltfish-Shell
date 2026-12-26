package com.sukisu.nova.ui.screen.activation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.AdbSavedConnections
import com.sukisu.nova.adb.PairingCodeAccessibilityService
import com.sukisu.nova.adb.SavedAdbConnection
import com.sukisu.nova.adb.ShellActivation
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.util.rememberShellActivationActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ActivationMethod(val titleRes: Int, val detailRes: Int) {
    WIRELESS(R.string.activation_wireless, R.string.activation_wireless_desc),
    TCP_DIRECT(R.string.activation_tcp_direct, R.string.activation_tcp_direct_desc),
    NO_DEBUG(R.string.activation_no_debug, R.string.activation_no_debug_desc),
    TERMINAL(R.string.activation_terminal, R.string.activation_terminal_desc),
    PC_CODE(R.string.activation_pc_code, R.string.activation_pc_code_desc),
    PC_TOOL(R.string.activation_pc_tool, R.string.activation_pc_tool_desc),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ActivationScreen(onBack: () -> Unit) {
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
                ActivationMethod.TERMINAL,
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
    val savedPrefs = remember { context.getSharedPreferences(AdbPairingService.SAVED_PREFS, 0) }
    var pairingState by remember { mutableStateOf(pairingPrefs.getString("state", "idle") ?: "idle") }
    var pairingMessage by remember { mutableStateOf(pairingPrefs.getString("result", "").orEmpty()) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var wirelessReminder by remember { mutableStateOf(false) }
    var savedConnections by remember { mutableStateOf(AdbSavedConnections.load(context)) }
    var forgetTarget by remember { mutableStateOf<SavedAdbConnection?>(null) }
    var showPairingDialog by remember { mutableStateOf(false) }
    var pairingHostInput by remember { mutableStateOf("127.0.0.1") }
    var pairingPortInput by remember { mutableStateOf(pairingPrefs.getInt("found_port", -1).takeIf { it > 0 }?.toString().orEmpty()) }
    var pairingCodeInput by remember { mutableStateOf("") }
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
    var pairingInputError by remember { mutableStateOf<String?>(null) }
    var accessibilityEnabled by remember { mutableStateOf(PairingCodeAccessibilityService.isEnabled(context)) }
    var pendingOpenSettings by remember { mutableStateOf(true) }
    var pendingFreshPairing by remember { mutableStateOf(false) }

    fun refreshSaved() {
        savedConnections = AdbSavedConnections.load(context)
    }

    fun applyPairingState(currentState: String, resultText: String? = null) {
        pairingState = currentState
        pairingMessage = resultText ?: pairingPrefs.getString("result", "").orEmpty()
        isConnecting = currentState in setOf("searching", "found", "working", "connecting")
        if (currentState == "found") {
            val discoveredPort = pairingPrefs.getInt("found_port", -1)
            if (discoveredPort > 0) pairingPortInput = discoveredPort.toString()
            val discoveredHost = pairingPrefs.getString("found_host", null).orEmpty()
            if (discoveredHost.isNotBlank() && (!showPairingDialog || pairingHostInput.isBlank())) {
                pairingHostInput = discoveredHost
            }
            if (selected == ActivationMethod.WIRELESS && !accessibilityEnabled && !showPairingDialog) {
                pairingCodeInput = ""
                pairingInputError = null
                showPairingDialog = true
            }
        } else if (currentState !in setOf("searching", "found")) {
            showPairingDialog = false
        }
    }

    fun waitingStatusFor(currentState: String): String = when (currentState) {
        "working" -> context.getString(R.string.pairing_working_text)
        "connecting" -> context.getString(R.string.pairing_connecting)
        "searching", "found" -> context.getString(R.string.activation_wait_pairing)
        else -> context.getString(R.string.activation_not_activated)
    }

    fun isWaitingForShellState(currentState: String): Boolean =
        currentState in setOf("working", "connecting")

    LaunchedEffect(shellActive) {
        if (shellActive) {
            isConnecting = false
            pairingError = null
            wirelessReminder = false
            status = context.getString(R.string.activation_connected)
            refreshSaved()
        } else if (status == context.getString(R.string.activation_connected)) {
            status = context.getString(R.string.activation_not_activated)
        }
    }

    DisposableEffect(pairingPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { statePrefs, key ->
            if (key == "state" || key == "result" || key == AdbPairingService.KEY_NEEDS_WIRELESS ||
                key == "found_port" || key == "found_host"
            ) {
                val currentState = statePrefs.getString("state", "idle") ?: "idle"
                applyPairingState(currentState)
                val activated = hasCurrentActivation()
                val needsWireless = statePrefs.getBoolean(AdbPairingService.KEY_NEEDS_WIRELESS, false)
                if (activated) {
                    status = context.getString(R.string.activation_connected)
                    pairingError = null
                    wirelessReminder = false
                    refreshSaved()
                } else {
                    status = context.getString(R.string.activation_not_activated)
                    if (selected == ActivationMethod.TCP_DIRECT) {
                        // TCP-direct errors stay inline in the panel instead of
                        // popping the wireless pairing result dialog.
                        pairingError = null
                        wirelessReminder = false
                        status = if (currentState in setOf("connecting", "working")) {
                            context.getString(R.string.activation_wait_auth)
                        } else {
                            context.getString(R.string.activation_not_activated)
                        }
                    } else if (selected == ActivationMethod.WIRELESS &&
                        currentState in setOf("searching", "found", "working", "connecting")
                    ) {
                        // Keep the waiting status while pairing / automatic port
                        // discovery runs in the background instead of flashing
                        // "not activated" on every preferences update.
                        status = waitingStatusFor(currentState)
                        if (currentState in setOf("working", "connecting")) {
                            wirelessReminder = false
                            pairingError = null
                        }
                    } else if ((currentState == "failed" || currentState == "waiting_wireless") && needsWireless) {
                        pairingError = null
                        wirelessReminder = true
                    } else if (currentState == "failed" && key == "result") {
                        pairingError = statePrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                    }
                }
            }
        }
        pairingPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pairingPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    DisposableEffect(savedPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == "devices_json" || key == "host" || key == "port") refreshSaved()
        }
        savedPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { savedPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = PairingCodeAccessibilityService.isEnabled(context)
        applyPairingState(pairingPrefs.getString("state", "idle") ?: "idle")
        refreshSaved()
        if (selected == ActivationMethod.WIRELESS &&
            pairingState in setOf("searching", "found") &&
            !accessibilityEnabled
        ) {
            // Returning from system Wireless debugging without accessibility:
            // immediately allow manual IP / pairing-port / code entry instead
            // of waiting for mDNS discovery.
            showPairingDialog = true
        }
        if (selected == ActivationMethod.WIRELESS && pairingState == "waiting_wireless") wirelessReminder = true
        if (hasCurrentActivation()) {
            status = context.getString(R.string.activation_connected)
            pairingError = null
            wirelessReminder = false
        } else {
            status = context.getString(R.string.activation_not_activated)
            if (selected == ActivationMethod.TCP_DIRECT) {
                pairingError = null
                wirelessReminder = false
                if (pairingState in setOf("connecting", "working")) {
                    status = context.getString(R.string.activation_wait_auth)
                }
            } else if (selected == ActivationMethod.WIRELESS &&
                pairingState in setOf("searching", "found", "working", "connecting")
            ) {
                // Returning from system settings / notification shade must not
                // reset the page to "not activated" while the background
                // connection loop is still working.
                status = waitingStatusFor(pairingState)
                if (pairingState in setOf("working", "connecting")) {
                    pairingError = null
                    wirelessReminder = false
                }
            } else if (pairingState == "failed" || pairingState == "waiting_wireless") {
                if (pairingPrefs.getBoolean(AdbPairingService.KEY_NEEDS_WIRELESS, false)) {
                    pairingError = null
                    wirelessReminder = true
                } else {
                    pairingError = pairingPrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                }
            }
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        if (startPairingService(context, reconnect = false, fresh = pendingFreshPairing)) {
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

    fun launchPairingFlow(openSettings: Boolean, fresh: Boolean = false) {
        if (ShellActivation.isActive(context)) {
            isConnecting = false
            showPairingDialog = false
            status = context.getString(R.string.activation_connected)
            return
        }
        pendingOpenSettings = openSettings
        pendingFreshPairing = fresh
        pairingError = null
        wirelessReminder = false
        pairingPrefs.edit().putBoolean("auto_capture_submitted", false).apply()
        val notificationPermissionMissing = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (notificationPermissionMissing) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        if (startPairingService(context, reconnect = false, fresh = fresh)) {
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

    /** Explicit "pair now" action: always starts a fresh pairing-code exchange. */
    fun beginFreshWirelessPairing() {
        launchPairingFlow(openSettings = true, fresh = true)
    }

    fun openManualPairingDialog() {
        applyPairingState(pairingPrefs.getString("state", "idle") ?: "idle")
        val discoveredHost = pairingPrefs.getString("found_host", null).orEmpty()
        val discoveredPort = pairingPrefs.getInt("found_port", -1)
        pairingHostInput = discoveredHost.ifBlank { "127.0.0.1" }
        if (discoveredPort > 0) pairingPortInput = discoveredPort.toString()
        val pendingCode = pairingPrefs.getString(AdbPairingService.KEY_PENDING_CODE, null)
            ?.trim().orEmpty().takeIf { it.matches(Regex("\\d{6}")) }
        if (pendingCode != null) pairingCodeInput = pendingCode
        pairingInputError = null
        pairingError = null
        when (pairingState) {
            "searching", "found" -> showPairingDialog = true
            "working" -> showPairingDialog = false
            else -> {
                // Always start a fresh pairing session when the previous state
                // is idle/connecting/failed. The dialog opens immediately and
                // accepts IP, pairing port and code manually, so it never waits
                // for mDNS discovery.
                showPairingDialog = true
                launchPairingFlow(openSettings = false, fresh = true)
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
        wirelessReminder = false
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

    fun reconnectRecord(record: SavedAdbConnection) {
        if (isConnecting && pairingState == "connecting") return
        pairingError = null
        wirelessReminder = false
        isConnecting = true
        status = context.getString(R.string.activation_wait_auth)
        startPairingService(context, reconnect = true)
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

    // Dedicated waiting state after the pairing code is accepted: the page
    // locks onto a spinner while the foreground service discovers the connect
    // port and verifies UID 2000. It disappears by itself the moment the Shell
    // session becomes active, revealing "已激活 · 工作中".
    val waitingForShell = !legacyTcpOnly && selected == ActivationMethod.WIRELESS &&
        !shellActive && isWaitingForShellState(pairingState) &&
        !showPairingDialog && !wirelessReminder && pairingError == null
    if (waitingForShell) {
        AlertDialog(
            onDismissRequest = { },
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
            ),
            title = { Text(stringResource(R.string.pairing_waiting_title)) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(34.dp), strokeWidth = 3.dp)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(
                                if (pairingState == "working") R.string.pairing_working_text
                                else R.string.pairing_waiting_connect
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            stringResource(R.string.pairing_waiting_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = { },
            dismissButton = {
                TextButton(onClick = {
                    runCatching { context.startService(AdbPairingService.disconnectIntent(context)) }
                    isConnecting = false
                    pairingState = "idle"
                    status = context.getString(R.string.activation_not_activated)
                }) { Text(stringResource(R.string.pairing_waiting_cancel)) }
            },
        )
    }

    if (showPairingDialog && !legacyTcpOnly && selected == ActivationMethod.WIRELESS) {
        val manualHost = pairingHostInput.trim().ifBlank { "127.0.0.1" }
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
                    Text(stringResource(R.string.pairing_manual_ip_hint))
                    OutlinedTextField(
                        value = pairingHostInput,
                        onValueChange = { value ->
                            pairingHostInput = value.filter { it.isLetterOrDigit() || it in ".:-_" }.take(64)
                            pairingInputError = null
                        },
                        label = { Text(stringResource(R.string.pairing_host_label)) },
                        singleLine = true,
                        trailingIcon = {
                            TextButton(onClick = {
                                pairingHostInput = clipboardHost(context)
                                pairingInputError = null
                            }) { Text("粘贴") }
                        },
                    )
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
                    if (pairingState !in setOf("searching", "found")) {
                        Text("正在启动配对会话，请稍候再提交…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    pairingInputError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                Button(
                    enabled = pairingState in setOf("searching", "found") &&
                        manualHost.isNotBlank() &&
                        parsedPort != null && parsedPort in 1..65535 &&
                        pairingCodeInput.length == 6,
                    onClick = {
                        if (pairingState !in setOf("searching", "found") || manualHost.isBlank() ||
                            parsedPort == null || parsedPort !in 1..65535 || pairingCodeInput.length != 6
                        ) {
                            pairingInputError = context.getString(R.string.pairing_invalid_input)
                        } else {
                            val intent = AdbPairingService.replyIntent(context, manualHost, parsedPort, pairingCodeInput)
                            runCatching { ContextCompat.startForegroundService(context, intent) }
                                .onSuccess {
                                    showPairingDialog = false
                                    pairingState = "working"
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

    // Forget a saved record (long-press on the record card, like aShell You).
    forgetTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { forgetTarget = null },
            title = { Text("忘记此设备？") },
            text = { Text("将移除 ${target.name}（${target.host}:${target.port}）的配对记录。ADB 密钥会保留，下次仍可重新配对。") },
            confirmButton = {
                Button(onClick = {
                    if (pairingState in setOf("connecting", "connected")) {
                        runCatching { context.startService(AdbPairingService.disconnectIntent(context)) }
                    }
                    AdbSavedConnections.remove(context, target.id)
                    refreshSaved()
                    forgetTarget = null
                }) { Text("忘记") }
            },
            dismissButton = {
                TextButton(onClick = { forgetTarget = null }) { Text(stringResource(android.R.string.cancel)) }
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
                text = {
                    Text(
                        message + "\n\n配对密钥已经保存，不需要再次配对；点击“重试连接”会直接重新获取 Shell 权限。",
                    )
                },
                confirmButton = {
                    Button(onClick = {
                        pairingError = null
                        isConnecting = true
                        status = context.getString(R.string.activation_wait_auth)
                        startPairingService(context, reconnect = true)
                    }) { Text("重试连接") }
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
                                    isConnecting = false
                                    status = context.getString(R.string.activation_connected)
                                    return@Button
                                }
                                if (selected == ActivationMethod.WIRELESS &&
                                    isWaitingForShellState(pairingState)
                                ) {
                                    // Already pairing / waiting in the background;
                                    // never force the user through a second pairing.
                                    return@Button
                                }
                                prefs.edit().putString("last_method", selected.name).apply()
                                isConnecting = true
                                pairingError = null
                                status = context.getString(
                                    if (selected == ActivationMethod.WIRELESS) R.string.activation_wait_pairing
                                    else R.string.activation_wait_auth,
                                )
                                when (selected) {
                                    ActivationMethod.WIRELESS -> {
                                        if (Build.VERSION.SDK_INT >= 37 &&
                                            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
                                        ) localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                                        else beginWirelessPairing()
                                    }
                                    ActivationMethod.TCP_DIRECT -> {
                                        connectTcpDirect()
                                    }
                                    ActivationMethod.NO_DEBUG -> {
                                        navigator.push(Route.NoDebugActivation)
                                        isConnecting = false
                                    }
                                    ActivationMethod.TERMINAL -> {
                                        navigator.push(Route.TerminalActivation)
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
                            MethodRow(ActivationMethod.WIRELESS, selected) { selected = it }
                            MethodRow(ActivationMethod.NO_DEBUG, selected) { selected = it }
                            MethodRow(ActivationMethod.TCP_DIRECT, selected) { selected = it }
                        } else {
                            MethodRow(ActivationMethod.TCP_DIRECT, selected) { selected = it }
                        }
                        MethodRow(ActivationMethod.TERMINAL, selected) { selected = it }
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
            } else if (selected == ActivationMethod.WIRELESS) {
                WirelessAdbPanel(
                    savedConnections = savedConnections,
                    pairingState = pairingState,
                    pairingMessage = pairingMessage,
                    accessibilityEnabled = accessibilityEnabled,
                    isConnected = shellActive,
                    onReconnect = { record -> reconnectRecord(record) },
                    onDisconnect = {
                        isConnecting = false
                        runCatching { context.startService(AdbPairingService.disconnectIntent(context)) }
                        status = context.getString(R.string.activation_not_activated)
                    },
                    onForget = { record -> forgetTarget = record },
                    onOpenPairing = {
                        if (savedConnections.isEmpty()) beginWirelessPairing() else beginFreshWirelessPairing()
                    },
                    onOpenManualPairing = { openManualPairingDialog() },
                    onEnableAccessibility = { openAccessibilitySettings(context) },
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
private fun WirelessAdbPanel(
    savedConnections: List<SavedAdbConnection>,
    pairingState: String,
    pairingMessage: String,
    accessibilityEnabled: Boolean,
    isConnected: Boolean,
    onReconnect: (SavedAdbConnection) -> Unit,
    onDisconnect: () -> Unit,
    onForget: (SavedAdbConnection) -> Unit,
    onOpenPairing: () -> Unit,
    onOpenManualPairing: () -> Unit,
    onEnableAccessibility: () -> Unit,
) {
    val connected = isConnected && pairingState == "connected"
    val reconnecting = pairingState in setOf("connecting", "working")
    val findingPairing = pairingState in setOf("searching", "found")
    val busy = reconnecting || findingPairing
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (busy) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            when (pairingState) {
                                "searching" -> "正在查找配对服务…"
                                "found" -> "已发现配对服务，等待配对码"
                                "working" -> "正在验证配对码…"
                                else -> if (accessibilityEnabled) "已配对，正在自动获取 Shell 权限…"
                                else "正在获取 Shell 权限…"
                            },
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            pairingMessage.ifBlank {
                                when (pairingState) {
                                    "found" -> "请查看系统配对码弹窗，或点下方“输入配对码”。"
                                    "connecting", "working" -> "配对密钥已保存，不再重复配对；成功后自动显示“已激活 · 工作中”。"
                                    else -> "保持系统“无线调试”开启，配对成功后会自动连接。"
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }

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
                    Text("连接信息", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val statusText = when {
                        connected -> "工作中"
                        busy -> "连接中"
                        savedConnections.isNotEmpty() -> "未连接"
                        else -> "待配对"
                    }
                    val statusColor = when {
                        connected -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                        busy -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(shape = RoundedCornerShape(50), color = statusColor.first) {
                        Text(
                            statusText,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = statusColor.second,
                        )
                    }
                }

                if (savedConnections.isEmpty()) {
                    Text(
                        "还没有连接记录。点击下方“无线调试配对”开始；配对成功后会自动连接，并在这里记录设备与端口。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    savedConnections.forEachIndexed { index, record ->
                        ConnectionInfoRow(
                            record = record,
                            isConnected = connected && index == 0,
                            isReconnecting = reconnecting && index == 0 && !connected,
                            onReconnect = { onReconnect(record) },
                            onDisconnect = onDisconnect,
                            onForget = { onForget(record) },
                        )
                    }
                }

                if (!connected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(onClick = onOpenPairing, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(if (savedConnections.isEmpty()) "无线调试配对" else "重新配对")
                        }
                        OutlinedButton(onClick = onOpenManualPairing) {
                            Text("输入配对码")
                        }
                    }
                } else {
                    Text(
                        "已激活 · 工作中，无需重复配对。",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (accessibilityEnabled) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                        Text(
                            "无障碍自动读取配对码已开启",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        TextButton(
                            onClick = onEnableAccessibility,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                        ) {
                            Text("开启无障碍自动读取配对码", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (savedConnections.isNotEmpty()) {
                        Text(
                            "· 长按记录可忘记",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConnectionInfoRow(
    record: SavedAdbConnection,
    isConnected: Boolean,
    isReconnecting: Boolean,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onForget: () -> Unit,
) {
    val timeFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val lastConnected = remember(record.lastConnectedAt) {
        if (record.lastConnectedAt > 0L) timeFormat.format(Date(record.lastConnectedAt)) else "刚刚"
    }
    val click = {
        if (!isConnected && !isReconnecting) onReconnect()
    }
    Surface(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = click, onLongClick = onForget),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(record.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                    if (record.isOwnDevice) {
                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Text(
                                "本机",
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                    if (isConnected) {
                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(
                                "已激活",
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
                Text(
                    "${record.host}:${record.port} · 上次连接 $lastConnected${if (isReconnecting) " · 正在重连…" else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            when {
                isReconnecting -> TextButton(onClick = onDisconnect, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("取消")
                }
                isConnected -> OutlinedButton(
                    onClick = onDisconnect,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) { Text("断开") }
                else -> Button(
                    onClick = onReconnect,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("重连")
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

private fun openAccessibilitySettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
}

private fun startPairingService(context: Context, reconnect: Boolean = false, fresh: Boolean = false): Boolean {
    val intent = when {
        fresh -> AdbPairingService.repairIntent(context)
        reconnect -> AdbPairingService.reconnectIntent(context)
        else -> AdbPairingService.startIntent(context)
    }
    return runCatching {
        ContextCompat.startForegroundService(context, intent)
        true
    }.onFailure {
        android.util.Log.e("SaltfishPairing", "Unable to start ADB pairing service", it)
    }.getOrDefault(false)
}

private fun startRepairService(context: Context): Boolean {
    return runCatching {
        ContextCompat.startForegroundService(context, AdbPairingService.repairIntent(context))
        true
    }.onFailure {
        android.util.Log.e("SaltfishPairing", "Unable to start ADB repair service", it)
    }.getOrDefault(false)
}

private fun openDeveloperOptions(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}

private fun openSelectedDebugSettings(context: Context, method: ActivationMethod) {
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

/** Reads an IPv4/hostname from clipboard text such as "192.168.1.5:38421". */
private fun clipboardHost(context: Context): String {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
    val raw = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
    val candidate = raw.substringBefore(':').trim()
    return candidate.filter { it.isLetterOrDigit() || it in ".:-_" }.take(64)
}

/** Reads digits from the clipboard for Shizuku-style pairing paste buttons. */
private fun clipboardDigits(context: Context, limit: Int, preferLastSegment: Boolean = false): String {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return ""
    val raw = clipboard.primaryClip?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    val source = if (preferLastSegment && raw.contains(':')) raw.substringAfterLast(':') else raw
    return source.filter(Char::isDigit).take(limit)
}