package com.sukisu.nova.ui.screen.settings

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.viewmodel.SettingsViewModel
import com.sukisu.nova.R

@Composable
fun SettingPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val settings = viewModel<SettingsViewModel>()
    val settingsUiState by settings.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val autostartPrefs = remember { context.getSharedPreferences("saltfish_shell_boot_autostart", Context.MODE_PRIVATE) }
    var shellBootAutostart by remember { mutableStateOf(autostartPrefs.getBoolean("enabled", false)) }
    var showUiStyleDialog by remember { mutableStateOf(false) }
    if (showUiStyleDialog) {
        AlertDialog(
            onDismissRequest = { showUiStyleDialog = false },
            title = { Text(stringResource(R.string.settings_ui_mode)) },
            text = { Text(stringResource(R.string.settings_ui_mode_summary)) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        settings.setUiMode(UiMode.Material.value)
                        showUiStyleDialog = false
                    }) { Text(stringResource(R.string.settings_ui_mode_material)) }
                    TextButton(onClick = {
                        settings.setUiMode(UiMode.Miuix.value)
                        showUiStyleDialog = false
                    }) { Text(stringResource(R.string.settings_ui_mode_miuix)) }
                }
            },
            dismissButton = {
                TextButton(onClick = { showUiStyleDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp)
            .padding(top = 24.dp, bottom = bottomInnerPadding + 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Column(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(stringResource(R.string.settings_title_custom), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

            SettingsSection(stringResource(R.string.settings_shell_features)) {
                SettingsAction(stringResource(R.string.settings_terminal), stringResource(R.string.settings_terminal_desc), Icons.Rounded.Terminal,
                    onClick = { navigator.push(Route.Terminal) })
                SettingsAction(stringResource(R.string.settings_performance), stringResource(R.string.settings_performance_desc), Icons.Rounded.Speed,
                    onClick = { navigator.push(Route.PerformanceBoost) })
                SettingsAction(stringResource(R.string.bypass_charging_title), stringResource(R.string.bypass_charging_desc), Icons.Rounded.BatteryChargingFull,
                    onClick = { navigator.push(Route.BypassCharging) })
                SettingsAction(stringResource(R.string.charging_limit_title), stringResource(R.string.charging_limit_desc), Icons.Rounded.BatteryChargingFull,
                    onClick = { navigator.push(Route.ChargingLimit) })
                SettingsAction(stringResource(R.string.live_fps_title), stringResource(R.string.live_fps_desc_short), Icons.Rounded.Speed,
                    onClick = { navigator.push(Route.LiveFps) })
                SettingsAction(stringResource(R.string.settings_battery), stringResource(R.string.settings_battery_desc), Icons.Rounded.BatteryChargingFull,
                    onClick = { navigator.push(Route.BatteryMagic) })
                SettingsAction(stringResource(R.string.game_performance_title), stringResource(R.string.game_performance_desc), Icons.Rounded.Speed,
                    onClick = { navigator.push(Route.GameHighPerformance) })
                SettingsAction(stringResource(R.string.island_title), stringResource(R.string.island_enable_desc), Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.DynamicIslandSettings) })
                SettingsAction("动画加速", "关闭/调快系统动画，提升流畅度", Icons.Rounded.Speed,
                    onClick = { navigator.push(Route.AnimationSpeed) })
                SettingsAction("内存清理", "清理后台进程与缓存，实时对比可用内存", Icons.Rounded.Memory,
                    onClick = { navigator.push(Route.MemoryCleanup) })
                SettingsAction("显示缩放", "降低逻辑分辨率与 DPI，减轻 GPU 负担", Icons.Rounded.DisplaySettings,
                    onClick = { navigator.push(Route.DisplayScale) })
            }

            SettingsSection("Root 功能") {
                SettingsSwitch(
                    title = "降权（SU 仅走 ADB/Shell）",
                    description = when (settingsUiState.shellSuAdbOnlyStatus) {
                        "unsupported" -> "当前内核不支持该功能"
                        "managed" -> "由模块/策略管控，不可手动修改"
                        "forced" -> "已被内核强制设置"
                        else -> "让 SU 请求只通过 Shell（UID 2000）执行，不直接提权"
                    },
                    checked = settingsUiState.isShellSuAdbOnlyEnabled,
                    enabled = settingsUiState.shellSuAdbOnlyStatus == "supported",
                    onCheckedChange = settings::setShellSuAdbOnlyEnabled,
                )
                SettingsSwitch(
                    title = "开机自启",
                    description = "开机后自动恢复 Shell 激活（需已配对；无 root 时无线调试重启后关闭，可能需手动打开）",
                    checked = shellBootAutostart,
                    enabled = true,
                    onCheckedChange = {
                        shellBootAutostart = it
                        autostartPrefs.edit().putBoolean("enabled", it).apply()
                    },
                )
            }

            SettingsSection(stringResource(R.string.settings_appearance)) {
                SettingsAction(stringResource(R.string.settings_custom_store), stringResource(R.string.settings_custom_store_desc), Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.ColorPalette()) })
                SettingsAction(stringResource(R.string.settings_ui_style), stringResource(R.string.settings_ui_style_desc), Icons.Rounded.Palette,
                    onClick = { showUiStyleDialog = true })
            }

            SettingsSection(stringResource(R.string.settings_more)) {
                SettingsAction(stringResource(R.string.settings_more), stringResource(R.string.settings_more_desc), Icons.Rounded.ExpandMore,
                    onClick = { navigator.push(Route.MoreSettings) })
            }
        }
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 4.dp))
            content()
        }
    }
}

@Composable
private fun SettingsAction(
    title: String,
    description: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean = true,
    trailing: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Text(trailing, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        } else {
            Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SettingsSwitch(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 10.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}
