package com.sukisu.nova.ui.screen.activation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.AdbSessionManager
import com.sukisu.nova.adb.DynamicIslandOverlayService
import com.sukisu.nova.R
import com.sukisu.nova.ui.util.getRootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ActivationMethod(val titleRes: Int, val detailRes: Int) {
    WIRELESS(R.string.activation_wireless, R.string.activation_wireless_desc),
    TERMINAL(R.string.activation_terminal, R.string.activation_terminal_desc),
    PC_CODE(R.string.activation_pc_code, R.string.activation_pc_code_desc),
    PC_TOOL(R.string.activation_pc_tool, R.string.activation_pc_tool_desc),
    ROOT(R.string.activation_root, R.string.activation_root_desc),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivationScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val prefs = remember { context.getSharedPreferences("saltfish_activation", 0) }
    val activationScope = rememberCoroutineScope()
    val wirelessAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
    val initialMethod = remember {
        runCatching { ActivationMethod.valueOf(prefs.getString("last_method", null) ?: "") }
            .getOrNull()
            ?.takeIf { it != ActivationMethod.WIRELESS || wirelessAvailable }
            ?: if (wirelessAvailable) ActivationMethod.WIRELESS else ActivationMethod.TERMINAL
    }
    var selected by remember { mutableStateOf(initialMethod) }
    var methodsExpanded by remember { mutableStateOf(true) }
    fun hasCurrentActivation(): Boolean {
        val started = prefs.getLong("activated_elapsed_realtime", 0L)
        val savedBoot = prefs.getInt("activation_boot_count", -1)
        val currentBoot = runCatching {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
        val backendAlive = when (prefs.getString("backend", null)) {
            "root" -> true
            "adb_shell" -> AdbSessionManager.isConnected()
            else -> false
        }
        return prefs.getBoolean("activated", false) && backendAlive &&
            started > 0L && started <= SystemClock.elapsedRealtime() &&
            ((currentBoot < 0 && savedBoot < 0) || savedBoot == currentBoot)
    }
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
    var pairingPortInput by remember { mutableStateOf(pairingPrefs.getInt("found_port", -1).takeIf { it > 0 }?.toString().orEmpty()) }
    var pairingCodeInput by remember { mutableStateOf("") }
    var pairingInputError by remember { mutableStateOf<String?>(null) }
    var showPairingDialog by remember { mutableStateOf(pairingPrefs.getString("state", "idle") in setOf("searching", "found")) }
    fun selectMethod(method: ActivationMethod) {
        selected = method
        if (method == ActivationMethod.WIRELESS && pairingState in setOf("searching", "found")) showPairingDialog = true
    }
    DisposableEffect(pairingPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { statePrefs, key ->
            if (key == "state") {
                pairingState = statePrefs.getString("state", "idle") ?: "idle"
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
            if (key == "result") {
                val activated = hasCurrentActivation()
                if (pairingState in setOf("connected", "success", "failed", "idle")) isConnecting = false
                if (activated) {
                    status = context.getString(R.string.activation_connected)
                    pairingError = null
                } else {
                    status = context.getString(R.string.activation_not_activated)
                    if (pairingState == "failed") {
                        pairingError = statePrefs.getString("result", null)?.takeIf { it.isNotBlank() }
                    }
                }
            }
        }
        pairingPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pairingPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        pairingState = pairingPrefs.getString("state", "idle") ?: "idle"
        if (pairingState in setOf("searching", "found") && selected == ActivationMethod.WIRELESS) {
            val discoveredPort = pairingPrefs.getInt("found_port", -1)
            if (discoveredPort > 0) pairingPortInput = discoveredPort.toString()
            showPairingDialog = true
        }
        isConnecting = pairingState in setOf("searching", "found", "working", "connecting")
        if (hasCurrentActivation()) {
            status = context.getString(R.string.activation_connected)
            pairingError = null
        } else {
            status = context.getString(R.string.activation_not_activated)
            if (pairingState == "failed") {
                pairingError = pairingPrefs.getString("result", null)?.takeIf { it.isNotBlank() }
            }
        }
    }

    fun activateWithRoot(terminalFallback: Boolean) {
        isConnecting = true
        status = context.getString(R.string.activation_wait_auth)
        activationScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    val shell = getRootShell()
                    val identity = shell.newJob().add("id -u").exec()
                    check(identity.isSuccess && identity.out.lastOrNull()?.trim() == "0") {
                        "Root authorization was not granted"
                    }
                    0
                }
            }
            if (result.isSuccess) {
                prefs.edit()
                    .putBoolean("activated", true)
                    .putString("backend", "root")
                    .putInt("shell_uid", 0)
                    .putInt("activation_boot_count", runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1))
                    .putLong("activated_elapsed_realtime", SystemClock.elapsedRealtime())
                    .apply()
                status = context.getString(R.string.activation_connected)
            } else {
                status = if (terminalFallback) {
                    context.getString(R.string.activation_terminal_requires_root)
                } else {
                    context.getString(R.string.activation_root_failed, result.exceptionOrNull()?.message.orEmpty())
                }
            }
            isConnecting = false
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted || canUseOverlayIsland(context)) {
            if (startPairingService(context)) {
                startDynamicIslandOverlay(context)
                openSelectedDebugSettings(context, selected)
            } else {
                isConnecting = false
                status = context.getString(R.string.pairing_start_failed)
                if (!canUseOverlayIsland(context)) openPairingNotificationSettings(context)
            }
        } else {
            isConnecting = false
            status = context.getString(R.string.pairing_notification_permission_required)
            openPairingNotificationSettings(context)
        }
    }

    fun beginWirelessPairing() {
        pairingPrefs.edit().putBoolean("auto_capture_submitted", false).apply()
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        val overlayAvailable = canUseOverlayIsland(context)
        val notificationPermissionMissing = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        // Request notification access even when the island can be shown: the notification
        // RemoteInput action is the recovery path if an OEM blocks overlay windows or IME.
        if (notificationPermissionMissing) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (notifications?.areNotificationsEnabled() != true && !overlayAvailable) {
            isConnecting = false
            status = context.getString(R.string.pairing_notification_permission_required)
            openPairingNotificationSettings(context)
        } else if (startPairingService(context)) {
            startDynamicIslandOverlay(context)
            openSelectedDebugSettings(context, selected)
        } else {
            isConnecting = false
            status = context.getString(R.string.pairing_start_failed)
            if (!overlayAvailable) openPairingNotificationSettings(context)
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
            title = { Text(stringResource(R.string.pairing_service_found_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.pairing_manual_dialog_hint))
                    OutlinedTextField(
                        value = pairingPortInput,
                        onValueChange = { pairingPortInput = it.filter(Char::isDigit).take(5); pairingInputError = null },
                        label = { Text(stringResource(R.string.pairing_port_label)) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = pairingCodeInput,
                        onValueChange = { pairingCodeInput = it.filter(Char::isDigit).take(6); pairingInputError = null },
                        label = { Text(stringResource(R.string.pairing_input_hint)) },
                        singleLine = true,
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
                                .onFailure { pairingInputError = it.message ?: context.getString(R.string.pairing_start_failed) }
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
                .padding(horizontal = 18.dp, vertical = 12.dp),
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
                                    ActivationMethod.ROOT -> activateWithRoot(terminalFallback = false)
                                    ActivationMethod.TERMINAL -> {
                                        // Android 10 and earlier use the non-interactive activation preflight.
                                        navigator.push(Route.TerminalDebug)
                                        isConnecting = false
                                    }
                                    ActivationMethod.PC_CODE -> {
                                        openDeveloperOptions(context)
                                        navigator.push(Route.PcCodeGuide)
                                        isConnecting = false
                                    }
                                    ActivationMethod.PC_TOOL -> {
                                        openDeveloperOptions(context)
                                        navigator.push(Route.PcToolGuide)
                                        isConnecting = false
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(if (isConnecting) R.string.activation_continue else R.string.activation_start)) }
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
                        }
                        if (!wirelessAvailable) {
                            MethodRow(ActivationMethod.TERMINAL, selected) { selectMethod(it) }
                        }
                        Text(stringResource(R.string.activation_pc), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 12.dp, top = 8.dp))
                        MethodRow(ActivationMethod.PC_CODE, selected) { selectMethod(it) }
                        MethodRow(ActivationMethod.PC_TOOL, selected) { selectMethod(it) }
                        MethodRow(ActivationMethod.ROOT, selected) { selectMethod(it) }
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
                                stringResource(R.string.pairing_notification_fallback_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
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


private fun openPairingNotificationSettings(context: android.content.Context) {
    val manager = context.getSystemService(android.app.NotificationManager::class.java)
    val channel = if (Build.VERSION.SDK_INT >= 26) manager?.getNotificationChannel("saltfish_adb_pairing_v2") else null
    val intent = if (Build.VERSION.SDK_INT >= 26 && channel?.importance == android.app.NotificationManager.IMPORTANCE_NONE) {
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, "saltfish_adb_pairing_v2")
    } else {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    runCatching { context.startActivity(intent) }
}

private fun canUseOverlayIsland(context: android.content.Context): Boolean {
    // Pairing owns a temporary island; the user's persistent-island toggle only
    // controls the idle/persistent presentation, not this pairing interaction.
    return Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(context)
}

private fun startPairingService(context: android.content.Context): Boolean {
    val notifications = context.getSystemService(android.app.NotificationManager::class.java)
    val overlayAvailable = canUseOverlayIsland(context)
    if (notifications?.areNotificationsEnabled() != true && !overlayAvailable) return false
    if (Build.VERSION.SDK_INT >= 26) {
        val channel = notifications?.getNotificationChannel("saltfish_adb_pairing_v2")
        if (channel?.importance == android.app.NotificationManager.IMPORTANCE_NONE && !overlayAvailable) return false
    }
    return runCatching {
        ContextCompat.startForegroundService(context, AdbPairingService.startIntent(context))
        true
    }.onFailure {
        android.util.Log.e("SaltfishPairing", "Unable to start ADB pairing service", it)
    }.getOrDefault(false)
}

private fun startDynamicIslandOverlay(context: android.content.Context) {
    if (Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(context)) {
        runCatching { context.startService(Intent(context, DynamicIslandOverlayService::class.java)) }
            .onFailure { android.util.Log.w("SaltfishPairing", "Unable to show Dynamic Island overlay", it) }
    }
}

private fun openDeveloperOptions(context: android.content.Context) {
    val pairingPrefs = context.getSharedPreferences(AdbPairingService.PREFS, 0)
    val pairingState = pairingPrefs.getString("state", "idle") ?: "idle"
    val islandEnabled = context.getSharedPreferences("saltfish_dynamic_island", 0).let { prefs ->
        prefs.getBoolean("enabled", false) && prefs.getBoolean("persistent", false)
    }
    if (Settings.canDrawOverlays(context) &&
        (pairingState in setOf("searching", "found", "working", "connecting") || islandEnabled)
    ) {
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DynamicIslandOverlayService::class.java)) }
    }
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
