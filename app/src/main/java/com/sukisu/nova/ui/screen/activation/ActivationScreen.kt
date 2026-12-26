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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.R
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.RootAccess
import com.sukisu.nova.adb.RootActivation
import com.sukisu.nova.adb.RootProbeResult
import com.sukisu.nova.adb.PairingCodeAccessibilityService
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
    val scope = rememberCoroutineScope()
    var rootProbe by remember { mutableStateOf<RootProbeResult?>(null) }
    var rootScanning by remember { mutableStateOf(false) }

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
                status = context.getString(R.string.activation_connected)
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
                                    } else {
                    status = context.getString(R.string.activation_not_activated)
                    if (selected == ActivationMethod.TCP_DIRECT) {
                        // TCP-direct errors stay inline in the panel instead of
                        // popping the wireless pairing result dialog.
                        pairingError = null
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
                                                pairingError = null
                        }
                    } else if ((currentState == "failed" || currentState == "waiting_wireless") && needsWireless) {
                        pairingError = statePrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                    } else if (currentState == "failed" && key == "result") {
                        pairingError = statePrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                    }
                }
            }
        }
        pairingPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pairingPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibilityEnabled = PairingCodeAccessibilityService.isEnabled(context)
        applyPairingState(pairingPrefs.getString("state", "idle") ?: "idle")
        if (selected == ActivationMethod.WIRELESS &&
            pairingState in setOf("searching", "found") &&
            !accessibilityEnabled
        ) {
            // Returning from system Wireless debugging without accessibility:
            // immediately allow manual IP / pairing-port / code entry instead
            // of waiting for mDNS discovery.
            showPairingDialog = true
        }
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
            } else if (selected == ActivationMethod.WIRELESS &&
                pairingState in setOf("searching", "found", "working", "connecting")
            ) {
                // Returning from system settings / notification shade must not
                // reset the page to "not activated" while the background
                // connection loop is still working.
                status = waitingStatusFor(pairingState)
                if (pairingState in setOf("working", "connecting")) {
                    pairingError = null
                            }
            } else if (pairingState == "failed" || pairingState == "waiting_wireless") {
                pairingError = pairingPrefs.getString("result", null)?.takeIf { it.isNotBlank() }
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

    fun launchPairingFlow(openSettings: Boolean, fresh: Boolean = false, openManualDialog: Boolean = true) {
        if (ShellActivation.isActive(context)) {
            isConnecting = false
            showPairingDialog = false
            status = context.getString(R.string.activation_connected)
            return
        }
        pendingOpenSettings = openSettings
        pendingFreshPairing = fresh
        pairingError = null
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
            } else if (openManualDialog) {
                showPairingDialog = true
            }
        } else {
            isConnecting = false
            status = "无法启动配对服务，请重试。"
        }
    }

    fun beginWirelessPairing() {
        val alreadyPaired = context.getSharedPreferences("saltfish_adb_keys", 0).getBoolean("paired", false)
        if (alreadyPaired) {
            // Shizuku-style one-tap start: reuse the paired key, stay on the
            // waiting page and never jump back into system settings.
            launchPairingFlow(openSettings = false, fresh = false, openManualDialog = false)
        } else {
            launchPairingFlow(openSettings = true)
        }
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
        !showPairingDialog && pairingError == null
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

    pairingError?.let { message ->
        val pairedKey = context.getSharedPreferences("saltfish_adb_keys", 0).getBoolean("paired", false)
        if (pairedKey && selected != ActivationMethod.ROOT_DEBUG) {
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
                            MethodRow(ActivationMethod.WIRELESS, selected) { selected = it }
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
                WirelessAdbPanel(
                    pairingState = pairingState,
                    pairingMessage = pairingMessage,
                    accessibilityEnabled = accessibilityEnabled,
                    isConnected = shellActive,
                    hasPairedKey = context.getSharedPreferences("saltfish_adb_keys", 0).getBoolean("paired", false),
                    onDisconnect = {
                        isConnecting = false
                        runCatching { context.startService(AdbPairingService.disconnectIntent(context)) }
                        status = context.getString(R.string.activation_not_activated)
                    },
                    onOpenPairing = { beginWirelessPairing() },
                    onRepair = { beginFreshWirelessPairing() },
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
private fun WirelessAdbPanel(
    pairingState: String,
    pairingMessage: String,
    accessibilityEnabled: Boolean,
    isConnected: Boolean,
    hasPairedKey: Boolean,
    onDisconnect: () -> Unit,
    onOpenPairing: () -> Unit,
    onRepair: () -> Unit,
    onOpenManualPairing: () -> Unit,
    onEnableAccessibility: () -> Unit,
) {
    val connected = isConnected && pairingState == "connected"
    val reconnecting = pairingState in setOf("connecting", "working")
    val findingPairing = pairingState in setOf("searching", "found")
    val busy = reconnecting || findingPairing
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (busy) {
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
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
                                else -> "正在连接，等待进入工作状态…"
                            },
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            pairingMessage.ifBlank {
                                when (pairingState) {
                                    "found" -> "查看系统配对码弹窗，或在下方手动输入配对码。"
                                    "working" -> "正在用同一把密钥完成配对。"
                                    else -> "成功后会自动获取 Shell 权限并显示“已激活 · 工作中”。"
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
        }

        Surface(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text("无线调试", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val statusText = when {
                        connected -> "工作中"
                        busy -> "连接中"
                        pairingState == "failed" -> "未连接"
                        else -> if (hasPairedKey) "已配对" else "待配对"
                    }
                    val statusColor = when {
                        connected -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
                        busy -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(shape = RoundedCornerShape(50), color = statusColor.first) {
                        Text(statusText, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = statusColor.second)
                    }
                }
                Text(
                    when {
                        connected -> "已激活 · 工作中。Shell 权限已验证为 UID 2000，无需重复配对。"
                        hasPairedKey -> "配对密钥已就绪：点“一键连接”直接连接并验证，不再重复配对。"
                        else -> "点“配对并连接”生成配对码，完成后自动连接并进入工作状态。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!connected) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = onOpenPairing, enabled = !busy, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text(if (hasPairedKey) "一键连接" else "配对并连接")
                        }
                        OutlinedButton(onClick = onOpenManualPairing, enabled = !busy) { Text("输入配对码") }
                    }
                    if (hasPairedKey) {
                        TextButton(onClick = onRepair, enabled = !busy, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text("重新配对（生成新的配对码）", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                } else {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("已激活 · 工作中", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                        OutlinedButton(onClick = onDisconnect) { Text("断开") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (accessibilityEnabled) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                        Text("无障碍自动读取配对码已开启", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    } else {
                        TextButton(onClick = onEnableAccessibility, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text("开启无障碍自动读取配对码", style = MaterialTheme.typography.labelSmall)
                        }
                    }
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