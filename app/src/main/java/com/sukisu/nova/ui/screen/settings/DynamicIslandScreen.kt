package com.sukisu.nova.ui.screen.settings

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.sukisu.nova.adb.DynamicIslandOverlayService

private const val ISLAND_PREFS = "saltfish_dynamic_island"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DynamicIslandSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences(ISLAND_PREFS, Activity.MODE_PRIVATE) }
    var enabled by remember { mutableStateOf(prefs.getBoolean("enabled", false)) }
    var position by remember { mutableStateOf(prefs.getString("position", "top") ?: "top") }
    var length by remember { mutableFloatStateOf(prefs.getFloat("length", 0.78f)) }
    var size by remember { mutableFloatStateOf(prefs.getFloat("size", 1f)) }
    var persistent by remember { mutableStateOf(prefs.getBoolean("persistent", false)) }
    fun hasNotificationAccess(): Boolean {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        val runtimeGranted = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val channelEnabled = Build.VERSION.SDK_INT < 26 ||
            manager?.getNotificationChannel("saltfish_adb_pairing_v2")?.importance != android.app.NotificationManager.IMPORTANCE_NONE
        return runtimeGranted && manager?.areNotificationsEnabled() == true && channelEnabled
    }
    var notificationGranted by remember { mutableStateOf(hasNotificationAccess()) }
    var overlayGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context))
    }
    var localNetworkGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED)
    }
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        localNetworkGranted = Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationGranted = hasNotificationAccess()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationGranted = hasNotificationAccess()
        overlayGranted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(context)
        localNetworkGranted = Build.VERSION.SDK_INT < 37 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
        if (enabled && overlayGranted) {
            runCatching { context.startService(Intent(context, DynamicIslandOverlayService::class.java)) }
        }
    }
    fun save() {
        prefs.edit().putBoolean("enabled", enabled).putString("position", position)
            .putFloat("length", length).putFloat("size", size).putBoolean("persistent", persistent).apply()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.island_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.activation_back))
                    }
                },
            )
        },
    ) { insets ->
        Column(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(26.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.island_enable), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.island_enable_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = enabled, onCheckedChange = {
                            enabled = it
                            save()
                            if (it && overlayGranted) {
                                runCatching { context.startService(Intent(context, DynamicIslandOverlayService::class.java)) }
                            } else if (!it) {
                                val pairingState = context.getSharedPreferences(
                                    com.sukisu.nova.adb.AdbPairingService.PREFS, Activity.MODE_PRIVATE,
                                ).getString("state", "idle")
                                if (pairingState !in setOf("searching", "found", "working", "connecting", "success", "connected", "failed")) {
                                    context.stopService(Intent(context, DynamicIslandOverlayService::class.java))
                                }
                            }
                        })
                    }
                    IslandPreview(position = position, length = length, size = size, persistent = persistent)
                    Text(stringResource(R.string.island_preview_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.island_position), fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { position = "top"; save() }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.island_position_top) + if (position == "top") " ✓" else "")
                        }
                        OutlinedButton(onClick = { position = "bottom"; save() }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.island_position_bottom) + if (position == "bottom") " ✓" else "")
                        }
                    }
                    Text(stringResource(R.string.island_length, (length * 100).toInt()), fontWeight = FontWeight.Medium)
                    Slider(value = length, onValueChange = { length = it; save() }, valueRange = 0.45f..1f)
                    Text(stringResource(R.string.island_size, (size * 100).toInt()), fontWeight = FontWeight.Medium)
                    Slider(value = size, onValueChange = { size = it; save() }, valueRange = 0.75f..1.3f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.island_persistent), fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.island_persistent_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = persistent, onCheckedChange = { persistent = it; save() })
                    }
                }
            }

            if (!localNetworkGranted) {
                PermissionGrantRow(
                    title = stringResource(R.string.island_permission_local_network),
                    action = stringResource(R.string.island_permission_go),
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 37) localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    },
                )
            }
            if (!overlayGranted) {
                PermissionGrantRow(
                    title = stringResource(R.string.island_permission_overlay),
                    action = stringResource(R.string.island_permission_go),
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            ))
                        }
                    },
                )
            }
            if (!notificationGranted) {
                PermissionGrantRow(
                    title = stringResource(R.string.island_permission_notifications),
                    action = stringResource(R.string.island_permission_go),
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun IslandPreview(position: String, length: Float, size: Float, persistent: Boolean) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (position == "top") IslandCapsule(length, size, persistent)
        Spacer(Modifier.padding(2.dp))
        if (position == "bottom") IslandCapsule(length, size, persistent)
    }
}

@Composable
private fun IslandCapsule(length: Float, size: Float, persistent: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(length).padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Card(
            shape = RoundedCornerShape(50),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.inverseSurface),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = (16 * size).dp, vertical = (9 * size).dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Notifications, contentDescription = null, tint = MaterialTheme.colorScheme.inverseOnSurface)
                Text(
                    stringResource(if (persistent) R.string.island_preview_standby else R.string.island_preview_pairing),
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun PermissionGrantRow(title: String, action: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Button(onClick = onClick) { Text(action) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreSettingsScreen(onBack: () -> Unit, onOpenAbout: () -> Unit, onOpenRepository: () -> Unit, onJoinGroup: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_more), fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.activation_back))
                    }
                },
            )
        },
    ) { insets ->
        Column(
            Modifier.fillMaxSize().padding(insets).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.settings_language_desc), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButtonLanguageChoices()
            PermissionGrantRow(
                title = stringResource(R.string.settings_open_source),
                action = stringResource(R.string.settings_choose),
                onClick = onOpenRepository,
            )
            PermissionGrantRow(
                title = stringResource(R.string.settings_join_qq),
                action = stringResource(R.string.settings_choose),
                onClick = onJoinGroup,
            )
            PermissionGrantRow(
                title = stringResource(R.string.settings_project_team),
                action = stringResource(R.string.settings_choose),
                onClick = onOpenAbout,
            )
        }
    }
}

@Composable
private fun TextButtonLanguageChoices() {
    val context = LocalContext.current
    val settings = androidx.lifecycle.viewmodel.compose.viewModel<com.sukisu.nova.ui.viewmodel.SettingsViewModel>()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.TextButton(onClick = { settings.setLanguage(context, "zh-CN") }) { Text("简体中文") }
        androidx.compose.material3.TextButton(onClick = { settings.setLanguage(context, "zh-TW") }) { Text("繁體中文") }
        androidx.compose.material3.TextButton(onClick = { settings.setLanguage(context, "en") }) { Text("English") }
    }
}
