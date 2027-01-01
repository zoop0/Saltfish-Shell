package com.sukisu.nova.ui.screen.settings

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import com.sukisu.nova.ui.component.LanguagePickerDialog
import com.sukisu.nova.ui.util.findActivity
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Route
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Notifications

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.rounded.Adb
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material.icons.rounded.DisplaySettings
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LayersClear
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sukisu.nova.R
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.component.KsuIsValid
import com.sukisu.nova.ui.component.Storefront
import com.sukisu.nova.ui.component.dialog.rememberLoadingDialog
import com.sukisu.nova.ui.component.miuix.AppCard
import com.sukisu.nova.ui.component.miuix.AppScaffold
import com.sukisu.nova.ui.component.miuix.SendLogDialog
import com.sukisu.nova.ui.component.profile.TemporaryRootPreferences
import com.sukisu.nova.ui.component.rebootlistpopup.rememberRebootAction
import com.sukisu.nova.ui.component.rebootlistpopup.rememberRebootChoices
import com.sukisu.nova.ui.component.uninstalldialog.UninstallDialog
import com.sukisu.nova.ui.screen.builtinzygisk.problemMessage
import com.sukisu.nova.ui.screen.builtinzygisk.problemTitle
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import com.sukisu.nova.ui.theme.LocalEnableBlur
import com.sukisu.nova.ui.theme.backgroundAwareCardColors
import com.sukisu.nova.ui.util.BlurredBar
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.util.rememberBlurBackdrop
import com.sukisu.nova.ui.viewmodel.MainPageRequest
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import com.sukisu.nova.ui.component.miuix.JellySwitchPreference as SwitchPreference
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.textStyles
import androidx.compose.ui.text.style.TextAlign
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlin.time.Duration.Companion.milliseconds

/**
 * @author weishu
 * @date 2023/1/1.
 */
@Composable
fun SettingPagerMiuix(
    uiState: SettingsUiState,
    actions: SettingsScreenActions,
    bottomInnerPadding: Dp,
    sectionRequest: MainPageRequest? = null,
    onSectionConsumed: (Long) -> Unit = {},
) {
    val scrollBehavior = MiuixScrollBehavior()
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    var showLanguageDialog by remember { mutableStateOf(false) }
    if (showLanguageDialog) {
        LanguagePickerDialog(
            currentTag = uiState.appLanguage,
            onDismiss = { showLanguageDialog = false },
            onSelect = { tag ->
                LocaleHelper.setLanguage(context, tag)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    context.findActivity()?.recreate()
                }
            },
        )
    }
    val anchorRequesters = remember { mutableMapOf<String, BringIntoViewRequester>() }
    fun requester(anchor: String): BringIntoViewRequester =
        anchorRequesters.getOrPut(anchor) { BringIntoViewRequester() }

    LaunchedEffect(sectionRequest?.token) {
        val request = sectionRequest ?: return@LaunchedEffect
        delay(120.milliseconds)
        val anchor = SettingsSection.normalize(request.section)
        val target = anchorRequesters[SettingsSection.cardFor(anchor)]
            ?: anchorRequesters[SettingsSection.GENERAL]
        target?.bringIntoView()
        onSectionConsumed(request.token)
    }
    
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()

    // ksud finishes the handover in the background; the dialog only asks how to finish it,
    // with the same reboot entries the Home page's menu offers. The action is created out
    // here so a late-load confirmation outlives this dialog.
    val rebootAction = rememberRebootAction()
    val rebootChoices = rememberRebootChoices()

    AppScaffold(
        containerColor = if (hasCustomBackground) Color.Transparent else colorScheme.surface,
        topBar = {
            BlurredBar(backdrop = backdrop, scrollBehavior = scrollBehavior) {
                TopAppBar(
                    color = Color.Transparent,
                    title = customText(CustomTextKey.PAGE_SETTINGS),
                    scrollBehavior = scrollBehavior
                )
            }
        },
        popupHost = { },
        contentWindowInsets = WindowInsets.systemBars.add(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
    ) { innerPadding ->
        Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxHeight()
                    .scrollEndHaptic()
                    .overScrollVertical()
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .padding(horizontal = 12.dp),
                contentPadding = innerPadding,
                overscrollEffect = null,
            ) {
                item {
                    AppCard(
                        modifier = Modifier
                            .bringIntoViewRequester(requester(SettingsSection.GENERAL))
                            .padding(top = 12.dp)
                            .fillMaxWidth(),
                        colors = backgroundAwareCardColors(),
                    ) {
                        OverlayDropdownPreference(
                            title = customText(CustomTextKey.SETTING_UI_MODE),
                            summary = stringResource(id = R.string.settings_ui_mode_summary),
                            items = UiMode.entries.map { it.name },
                            startAction = {
                                Icon(
                                    Icons.Rounded.DisplaySettings,
                                    modifier = Modifier.padding(end = 6.dp),
                                    contentDescription = customText(CustomTextKey.SETTING_UI_MODE),
                                    tint = colorScheme.onBackground
                                )
                            },
                            selectedIndex = if (uiState.uiMode == UiMode.Material.value) 1 else 0,
                            onSelectedIndexChange = actions.onSetUiModeIndex
                        )
                        val languageSystemLabel = stringResource(id = R.string.settings_language_system)
                        val languageTags = remember { listOf(LocaleHelper.SYSTEM) + LocaleHelper.SUPPORTED_TAGS }
                        val languageNames = remember(languageSystemLabel) {
                            languageTags.map { if (it.isEmpty()) languageSystemLabel else LocaleHelper.displayName(it) }
                        }
                        val safeLanguageIndex = languageTags.indexOf(uiState.appLanguage).coerceAtLeast(0)
                        ArrowPreference(
                            title = customText(CustomTextKey.SETTING_LANGUAGE),
                            summary = stringResource(id = R.string.settings_language_summary) + " · " +
                                languageNames.getOrElse(safeLanguageIndex) { "" },
                            startAction = {
                                Icon(
                                    Icons.Rounded.Language,
                                    modifier = Modifier.padding(end = 6.dp),
                                    contentDescription = customText(CustomTextKey.SETTING_LANGUAGE),
                                    tint = colorScheme.onBackground
                                )
                            },
                            onClick = { showLanguageDialog = true }
                        )
                        val themeTitle = customText(CustomTextKey.PAGE_APPEARANCE)
                        ArrowPreference(
                            title = themeTitle,
                            summary = stringResource(id = R.string.settings_theme_summary),
                            startAction = {
                                Icon(
                                    Icons.Rounded.Palette,
                                    modifier = Modifier.padding(end = 6.dp),
                                    contentDescription = themeTitle,
                                    tint = colorScheme.onBackground
                                )
                            },
                            onClick = actions.onOpenTheme
                        )


                        val themeStoreTitle = customText(CustomTextKey.PAGE_THEME_STORE)
                        ArrowPreference(
                            title = themeStoreTitle,
                            summary = stringResource(R.string.theme_store_summary),
                            startAction = {
                                Icon(
                                    Icons.Rounded.Storefront,
                                    modifier = Modifier.padding(end = 6.dp),
                                    contentDescription = themeStoreTitle,
                                    tint = colorScheme.onBackground
                                )
                            },
                            onClick = actions.onOpenThemeStore
                        )
                    }

                    AppCard(
                        modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
                        colors = backgroundAwareCardColors(),
                    ) {
                        ArrowPreference(
                            title = stringResource(R.string.settings_terminal),
                            summary = stringResource(R.string.settings_terminal_desc),
                            startAction = { Icon(Icons.Rounded.Terminal, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.Terminal) },
                        )
                        ArrowPreference(
                            title = "使用 Shizuku 激活",
                            summary = "已安装 Shizuku 时直接复用其 Shell，无需重复无线配对",
                            startAction = { Icon(Icons.Rounded.Security, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.ShizukuActivation) },
                        )
                        ArrowPreference(
                            title = "咸鱼临时 Root",
                            summary = "四系优先 · 自动扫描内核指纹 · 临时 Root",
                            startAction = { Icon(Icons.Rounded.Terminal, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.XianyuRoot) },
                        )
                        ArrowPreference(
                            title = "性能提升",
                            summary = "一键开启性能优化（固定性能模式 / 动画加速 / 显示缩放）",
                            startAction = { Icon(Icons.Rounded.Speed, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.PerformanceBoost) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.game_performance_title),
                            summary = stringResource(R.string.game_performance_desc),
                            startAction = { Icon(Icons.Rounded.Speed, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.GameHighPerformance) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.live_fps_title),
                            summary = stringResource(R.string.live_fps_desc_short),
                            startAction = { Icon(Icons.Rounded.Speed, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.LiveFps) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.whale_ai_title),
                            summary = stringResource(R.string.whale_ai_desc),
                            startAction = { Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.WhaleAi) },
                        )
                    }

                    AppCard(
                        modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
                        colors = backgroundAwareCardColors(),
                    ) {
                        SwitchPreference(
                            title = "降权（SU 仅走 ADB/Shell）",
                            summary = when (uiState.shellSuAdbOnlyStatus) {
                                "unsupported" -> "当前内核不支持该功能"
                                "managed" -> "由模块/策略管控，不可手动修改"
                                "forced" -> "已被内核强制设置"
                                else -> "让 SU 请求只通过 Shell（UID 2000）执行，不直接提权"
                            },
                            startAction = { Icon(Icons.Rounded.Security, contentDescription = null, tint = colorScheme.onBackground) },
                            enabled = uiState.shellSuAdbOnlyStatus == "supported",
                            checked = uiState.isShellSuAdbOnlyEnabled,
                            onCheckedChange = actions.onSetShellSuAdbOnlyEnabled,
                        )
                    }

                    AppCard(
                        modifier = Modifier.padding(top = 12.dp).fillMaxWidth(),
                        colors = backgroundAwareCardColors(),
                    ) {
                        ArrowPreference(
                            title = stringResource(R.string.settings_more),
                            summary = stringResource(R.string.settings_more_desc),
                            startAction = { Icon(Icons.Rounded.Settings, contentDescription = null, tint = colorScheme.onBackground) },
                            onClick = { navigator.push(Route.MoreSettings) },
                        )
                    }

                    Spacer(Modifier.height(bottomInnerPadding))
                }
            }
        }
    }
}
