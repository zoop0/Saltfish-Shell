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
import androidx.compose.material.icons.rounded.Brush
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.viewmodel.SettingsViewModel

@Composable
fun SettingPager(
    navigator: Navigator,
    bottomInnerPadding: Dp,
    isCurrentPage: Boolean = true,
) {
    val context = LocalContext.current
    val settings = viewModel<SettingsViewModel>()
    var languagePanel by remember { mutableStateOf(false) }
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
            Text("设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

            SettingsSection("功能") {
                SettingsAction(
                    "针对 Root 设备开机自启",
                    "仅对已检测到 Root 环境的设备生效",
                    Icons.Rounded.PowerSettingsNew,
                    enabled = false,
                    onClick = { Toast.makeText(context, "Root 开机自启尚未接入真实服务", Toast.LENGTH_SHORT).show() },
                )
                SettingsAction(
                    "针对 Root 设备自动降权 SU",
                    "仅对支持对应 SU 策略的 Root 环境开放",
                    Icons.Rounded.PowerSettingsNew,
                    enabled = false,
                    onClick = { Toast.makeText(context, "SU 自动降权尚未接入真实服务", Toast.LENGTH_SHORT).show() },
                )
            }

            SettingsSection("功能 · Shell 指令") {
                SettingsAction("提升性能", "通过已验证的 Shell 会话执行性能配置", Icons.Rounded.Speed,
                    onClick = { Toast.makeText(context, "请先完成 Shell 激活；性能指令执行器尚未接入", Toast.LENGTH_SHORT).show() })
                SettingsAction("指令终端", "打开 Shell 命令终端", Icons.Rounded.Terminal,
                    onClick = { navigator.push(Route.Tool) })
                SettingsAction("电池魔术师", "进入电量显示模拟工具", Icons.Rounded.BatteryChargingFull,
                    onClick = { Toast.makeText(context, "电池魔术师页面尚未实现，当前不会修改系统电量", Toast.LENGTH_SHORT).show() })
            }

            SettingsSection("外观与主题") {
                SettingsAction("主题商店", "浏览、下载并应用主题", Icons.Rounded.Palette,
                    onClick = { navigator.push(Route.ThemeStore()) })
                SettingsAction("自定义商店", "自定义配色、玻璃质感、仿 iOS 与仿小米风格", Icons.Rounded.Brush,
                    onClick = { navigator.push(Route.ColorPalette()) })
                SettingsAction("自定义主题", "进入主题编辑页面；可设置背景图片与主题外观", Icons.Rounded.Brush,
                    onClick = { navigator.push(Route.AdaptiveThemeBuilder) })
                SettingsAction("上传背景图片", "选择图片并裁剪为应用背景", Icons.Rounded.Palette,
                    onClick = { imagePicker.launch("image/*") })
                SettingsAction("界面风格", "切换 Material 与 Miuix 风格", Icons.Rounded.Palette,
                    onClick = { settings.setUiMode(UiMode.Miuix.value) })
            }

            SettingsSection("更多设置") {
                SettingsAction("语言", "简体中文 · 繁體中文 · English", Icons.Rounded.Language,
                    trailing = "选择", onClick = { languagePanel = true })
                SettingsAction("查看开源项目", "Saltfish Shell 项目仓库", Icons.Rounded.Code,
                    onClick = { navigator.push(Route.About) })
                SettingsAction("加入我们的QQ群", "QQ群 832577003", Icons.Rounded.Code,
                    onClick = {
                        runCatching {
                            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://qm.qq.com/cgi-bin/qm/qr?group_code=832577003"))
                            context.startActivity(intent)
                        }
                    })
            }

            SettingsSection("项目团队") {
                SettingsAction("关于 Saltfish Shell", "作者、研发团队与上游贡献者", Icons.Rounded.Code,
                    onClick = { navigator.push(Route.About) })
            }
        }
    }

    if (languagePanel) {
        AlertDialog(
            onDismissRequest = { languagePanel = false },
            title = { Text("语言") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { settings.setLanguage(context, "zh-CN"); languagePanel = false }) { Text("简体中文") }
                    TextButton(onClick = { settings.setLanguage(context, "zh-TW"); languagePanel = false }) { Text("繁體中文") }
                    TextButton(onClick = { settings.setLanguage(context, "en"); languagePanel = false }) { Text("English") }
                }
            },
            confirmButton = { TextButton(onClick = { languagePanel = false }) { Text("关闭") } },
        )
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
