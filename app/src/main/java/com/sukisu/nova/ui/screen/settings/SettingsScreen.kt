package com.sukisu.nova.ui.screen.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.viewmodel.SettingsViewModel
import com.sukisu.nova.R
import kotlinx.coroutines.launch

@Composable
fun SettingPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val settings = viewModel<SettingsViewModel>()
    val scope = rememberCoroutineScope()
    var bootEnabled by remember { mutableStateOf(false) }
    var bootLoading by remember { mutableStateOf(true) }
    var suDowngradeEnabled by remember { mutableStateOf(false) }
    var showUiStyleDialog by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        bootEnabled = RootStartupManager.isEnabled(context)
        suDowngradeEnabled = context.getSharedPreferences("saltfish_security", 0).getBoolean("auto_downgrade_su", false)
        bootLoading = false
    }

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

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            settings.stagePickedBackground(context, uri) { stagedPath ->
                if (!stagedPath.isNullOrBlank()) navigator.push(Route.BackgroundCrop(stagedPath))
            }
        }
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

            SettingsSection(stringResource(R.string.settings_feature)) {
                SettingsToggleAction(
                    title = stringResource(R.string.settings_root_autostart),
                    description = stringResource(R.string.settings_root_autostart_desc),
                    checked = bootEnabled,
                    loading = bootLoading,
                    onCheckedChange = { checked ->
                        scope.launch {
                            bootLoading = true
                            val result = runCatching {
                                RootStartupManager.setEnabled(checked, context.packageName, context)
                            }
                            if (result.isSuccess) {
                                bootEnabled = checked
                                Toast.makeText(
                                    context,
                                    context.getString(if (checked) R.string.settings_root_autostart_enabled else R.string.settings_root_autostart_disabled),
                                    Toast.LENGTH_LONG,
                                ).show()
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.settings_root_autostart_failed, result.exceptionOrNull()?.message.orEmpty()),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                            bootLoading = false
                        }
                    },
                )
                SettingsToggleAction(
                    title = stringResource(R.string.settings_su_downgrade),
                    description = stringResource(R.string.settings_su_downgrade_desc),
                    checked = suDowngradeEnabled,
                    loading = false,
                    onCheckedChange = { checked ->
                        context.getSharedPreferences("saltfish_security", 0)
                            .edit().putBoolean("auto_downgrade_su", checked).apply()
                        suDowngradeEnabled = checked
                        Toast.makeText(
                            context,
                            context.getString(if (checked) R.string.settings_su_downgrade_enabled else R.string.settings_su_downgrade_disabled),
                            Toast.LENGTH_LONG,
                        ).show()
                    },
                )
            }

            SettingsSection(stringResource(R.string.settings_shell_features)) {
                SettingsAction(stringResource(R.string.settings_performance), stringResource(R.string.settings_performance_desc), Icons.Rounded.Speed,
                    onClick = { navigator.push(Route.PerformanceBoost) })
                SettingsAction(stringResource(R.string.settings_terminal), stringResource(R.string.settings_terminal_desc), Icons.Rounded.Terminal,
                    onClick = { navigator.push(Route.Terminal) })
                SettingsAction(stringResource(R.string.settings_battery), stringResource(R.string.settings_battery_desc), Icons.Rounded.BatteryChargingFull,
                    onClick = { navigator.push(Route.BatteryMagic) })
            }

            SettingsSection(stringResource(R.string.settings_appearance)) {
                SettingsAction(stringResource(R.string.settings_theme_store), stringResource(R.string.settings_theme_store_desc), Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.ThemeStore()) })
                SettingsAction(stringResource(R.string.settings_custom_store), stringResource(R.string.settings_custom_store_desc), Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.ColorPalette()) })
                SettingsAction(stringResource(R.string.settings_custom_theme), stringResource(R.string.settings_custom_theme_desc), Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.AdaptiveThemeBuilder) })
                SettingsAction(stringResource(R.string.settings_upload_bg), stringResource(R.string.settings_upload_bg_desc), Icons.Rounded.Palette,
                    onClick = { imagePicker.launch("image/*") })
                SettingsAction(stringResource(R.string.settings_ui_style), stringResource(R.string.settings_ui_style_desc), Icons.Rounded.Palette,
                    onClick = { showUiStyleDialog = true })
                SettingsAction(stringResource(R.string.island_title), stringResource(R.string.island_enable_desc), Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.DynamicIslandSettings) })
            }

            SettingsSection(stringResource(R.string.settings_more)) {
                SettingsAction(stringResource(R.string.settings_more), stringResource(R.string.settings_more_desc), Icons.Rounded.ExpandMore,
                    onClick = { navigator.push(Route.MoreSettings) })
            }
        }
    }
}

@Composable
private fun SettingsToggleAction(
    title: String,
    description: String,
    checked: Boolean,
    loading: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, enabled = !loading, onCheckedChange = onCheckedChange)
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
