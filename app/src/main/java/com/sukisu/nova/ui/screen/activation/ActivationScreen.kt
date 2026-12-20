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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.sukisu.nova.ui.MainActivity
import com.sukisu.nova.adb.AdbPairingService
import com.sukisu.nova.adb.DynamicIslandOverlayService
import com.sukisu.nova.R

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
    var status by remember { mutableStateOf(context.getString(R.string.activation_not_activated)) }
    var isConnecting by remember { mutableStateOf(false) }
    val islandPrefs = remember { context.getSharedPreferences("saltfish_dynamic_island", 0) }
    val pairingPrefs = remember { context.getSharedPreferences(AdbPairingService.PREFS, 0) }
    var pairingState by remember { mutableStateOf(pairingPrefs.getString("state", "idle") ?: "idle") }
    var pairingPort by remember { mutableStateOf(pairingPrefs.getInt("found_port", -1)) }
    var pairingCode by remember { mutableStateOf("") }
    DisposableEffect(pairingPrefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key == "state") pairingState = prefs.getString("state", "idle") ?: "idle"
            if (key == "found_port") pairingPort = prefs.getInt("found_port", -1)
            if (key == "result") {
                isConnecting = false
                status = prefs.getString("result", context.getString(R.string.pairing_failed))
                    ?: context.getString(R.string.pairing_failed)
            }
        }
        pairingPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { pairingPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var islandEnabled by remember { mutableStateOf(islandPrefs.getBoolean("enabled", false)) }
    var overlayPermissionGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context))
    }
    var islandPosition by remember { mutableStateOf(islandPrefs.getString("position", "top") ?: "top") }
    var islandPersistent by remember { mutableStateOf(islandPrefs.getBoolean("persistent", false)) }
    var islandLength by remember { mutableStateOf(islandPrefs.getFloat("length", 0.78f)) }
    var islandSize by remember { mutableStateOf(islandPrefs.getFloat("size", 1f)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        pairingState = pairingPrefs.getString("state", "idle") ?: "idle"
        pairingPort = pairingPrefs.getInt("found_port", -1)
        islandEnabled = islandPrefs.getBoolean("enabled", false)
        islandPosition = islandPrefs.getString("position", "top") ?: "top"
        overlayPermissionGranted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)
        islandPersistent = islandPrefs.getBoolean("persistent", false)
        islandLength = islandPrefs.getFloat("length", 0.78f)
        islandSize = islandPrefs.getFloat("size", 1f)
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            if (startPairingService(context)) {
                startDynamicIslandOverlay(context)
                openSelectedDebugSettings(context, selected)
            } else {
                isConnecting = false
                status = context.getString(R.string.pairing_start_failed)
            }
        } else {
            isConnecting = false
            status = context.getString(R.string.pairing_notification_permission_required)
        }
    }

    fun beginWirelessPairing() {
        val notifications = context.getSystemService(android.app.NotificationManager::class.java)
        val overlayAvailable = canUseOverlayIsland(context)
        val notificationPermissionMissing = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (notificationPermissionMissing && !overlayAvailable) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (notifications?.areNotificationsEnabled() != true && !overlayAvailable) {
            isConnecting = false
            status = context.getString(R.string.pairing_notification_permission_required)
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
            }
        } else if (startPairingService(context)) {
            startDynamicIslandOverlay(context)
            openSelectedDebugSettings(context, selected)
        } else {
            isConnecting = false
            status = context.getString(R.string.pairing_start_failed)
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
            if (islandEnabled && !overlayPermissionGranted && islandPosition == "top" && (islandPersistent || isConnecting || pairingState in setOf("searching", "found", "working"))) {
                IslandStatusCapsule(islandLength, islandSize, pairingState, status, pairingCode, pairingPort > 0,
                    { pairingCode = it.filter(Char::isDigit).take(6) }) {
                    if (pairingCode.length == 6 && pairingPort > 0) {
                        ContextCompat.startForegroundService(context, AdbPairingService.replyIntent(context, pairingPort, pairingCode))
                        pairingState = "working"
                    }
                }
            }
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
                                status = context.getString(if (selected == ActivationMethod.WIRELESS) R.string.activation_wait_pairing else R.string.activation_wait_auth)
                                if (selected == ActivationMethod.WIRELESS) {
                                    if (Build.VERSION.SDK_INT >= 37 &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                                    } else {
                                        beginWirelessPairing()
                                    }
                                } else {
                                    openSelectedDebugSettings(context, selected)
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(if (isConnecting) R.string.activation_continue else R.string.activation_start)) }
                        OutlinedButton(
                            onClick = {
                                isConnecting = false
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
                            MethodRow(ActivationMethod.WIRELESS, selected) { selected = it }
                        }
                        MethodRow(ActivationMethod.TERMINAL, selected) { selected = it }
                        Text(stringResource(R.string.activation_pc), style = MaterialTheme.typography.labelLarge,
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
                        Text(stringResource(R.string.activation_wireless_title), fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(
                            stringResource(R.string.activation_wireless_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        if (pairingState == "found" && !islandEnabled) {
                            Text(stringResource(R.string.pairing_island_found), fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer)
                            OutlinedTextField(
                                value = pairingCode,
                                onValueChange = { pairingCode = it.filter(Char::isDigit).take(6) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text(stringResource(R.string.pairing_input_hint)) },
                            )
                            Button(
                                onClick = {
                                    if (pairingCode.length == 6) {
                                        ContextCompat.startForegroundService(context,
                                            AdbPairingService.replyIntent(context, pairingPort, pairingCode))
                                        pairingState = "working"
                                    }
                                },
                                enabled = pairingCode.length == 6 && pairingPort > 0,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.pairing_enter_code)) }
                        }
                    }
                }
            } else {
                Text(stringResource(selected.detailRes), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (islandEnabled && !overlayPermissionGranted && islandPosition == "bottom" && (islandPersistent || isConnecting || pairingState in setOf("searching", "found", "working"))) {
                IslandStatusCapsule(islandLength, islandSize, pairingState, status, pairingCode, pairingPort > 0,
                    { pairingCode = it.filter(Char::isDigit).take(6) }) {
                    if (pairingCode.length == 6 && pairingPort > 0) {
                        ContextCompat.startForegroundService(context, AdbPairingService.replyIntent(context, pairingPort, pairingCode))
                        pairingState = "working"
                    }
                }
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

private fun canUseOverlayIsland(context: android.content.Context): Boolean {
    val prefs = context.getSharedPreferences("saltfish_dynamic_island", 0)
    return prefs.getBoolean("enabled", false) && Build.VERSION.SDK_INT >= 23 && Settings.canDrawOverlays(context)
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
    val prefs = context.getSharedPreferences("saltfish_dynamic_island", 0)
    if (prefs.getBoolean("enabled", false) && Build.VERSION.SDK_INT >= 26 &&
        Settings.canDrawOverlays(context)
    ) {
        runCatching { context.startService(Intent(context, DynamicIslandOverlayService::class.java)) }
            .onFailure { android.util.Log.w("SaltfishPairing", "Unable to show Dynamic Island overlay", it) }
    }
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

@Composable
private fun IslandStatusCapsule(
    length: Float,
    size: Float,
    state: String,
    fallbackStatus: String,
    code: String,
    canSubmit: Boolean,
    onCodeChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Card(
            modifier = Modifier.fillMaxWidth(length),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.inverseSurface),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = (14 * size).dp, vertical = (10 * size).dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val label = when (state) {
                    "searching" -> R.string.pairing_island_searching
                    "found" -> R.string.pairing_island_found
                    "working" -> R.string.pairing_island_working
                    "success" -> R.string.pairing_island_success
                    "failed" -> R.string.pairing_island_failed
                    else -> R.string.pairing_island_ready
                }
                Text(
                    text = if (state == "idle") fallbackStatus else stringResource(label),
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                if (state == "found") {
                    OutlinedTextField(
                        value = code,
                        onValueChange = onCodeChange,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.pairing_input_hint)) },
                    )
                    Button(onClick = onSubmit, enabled = code.length == 6 && canSubmit, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.pairing_enter_code))
                    }
                }
            }
        }
    }
}
