package com.sukisu.nova.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import com.sukisu.nova.data.repository.UpdateServerMonitor
import com.sukisu.nova.ui.component.splash.SplashScreen
import com.sukisu.nova.ui.component.AppUpdateGate
import com.sukisu.nova.ui.component.AppAnnouncementGate
import com.sukisu.nova.ui.component.AppStartupPrefetch
import com.sukisu.nova.ui.theme.LocalAppBackgroundBackdrop
import com.sukisu.nova.ui.theme.LocalAppSettings
import com.sukisu.nova.ui.theme.MaterialExpressivePalette
import com.sukisu.nova.ui.theme.LocalBackgroundImagePath
import com.sukisu.nova.ui.theme.LocalCardBackgroundAlpha
import com.sukisu.nova.ui.theme.appearanceImageEffects
import java.io.File
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults.flingBehavior
import androidx.compose.foundation.pager.PagerDefaults.pageNestedScrollConnection
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import com.sukisu.nova.ui.component.bottombar.BottomBar
import com.sukisu.nova.ui.component.bottombar.MainPagerState
import com.sukisu.nova.ui.component.bottombar.NavigationBadgeState
import com.sukisu.nova.ui.component.bottombar.SideRail
import com.sukisu.nova.ui.component.bottombar.rememberMainPagerState
import com.sukisu.nova.ui.component.bottombar.useNavigationRail
import com.sukisu.nova.ui.kernelFlash.KernelFlashScreen
import com.sukisu.nova.ui.navigation3.IntentDispatcher
import com.sukisu.nova.ui.navigation3.LocalNavigator
import com.sukisu.nova.ui.navigation3.Navigator
import com.sukisu.nova.ui.navigation3.CommandStoreRoute
import com.sukisu.nova.ui.navigation3.Route
import com.sukisu.nova.ui.navigation3.rememberNavigator
import com.sukisu.nova.ui.screen.about.AboutScreen
import com.sukisu.nova.ui.screen.commandstore.CommandStoreScreen
import com.sukisu.nova.ui.screen.donation.DonationScreen
import com.sukisu.nova.ui.screen.settings.AnimationSpeedScreen
import com.sukisu.nova.ui.screen.settings.DisplayScaleScreen
import com.sukisu.nova.ui.screen.settings.PerformanceBoostScreen
import com.sukisu.nova.ui.screen.settings.LiveFpsScreen
import com.sukisu.nova.ui.screen.settings.GameHighPerformanceScreen
import com.sukisu.nova.ui.screen.scripts.TerminalScreen
import com.sukisu.nova.ui.screen.xianyuroot.XianyuRootSession
import com.sukisu.nova.ui.screen.xianyuroot.XianyuTempRootScreen
import com.sukisu.nova.ui.screen.activation.PcDebugGuideScreen
import com.sukisu.nova.ai.api.AiFeatureBridge
import com.sukisu.nova.ai.host.ManagerAiTarget
import com.sukisu.nova.ui.screen.appicon.AppIconScreen
import com.sukisu.nova.ui.screen.customtext.CustomTextScreen
import com.sukisu.nova.ui.screen.account.AccountScreen
import com.sukisu.nova.ui.screen.themestore.ThemeStoreScreen
import com.sukisu.nova.ui.screen.themestore.ThemeStoreSourcesScreen
import com.sukisu.nova.ui.util.LocalCustomTexts
import com.sukisu.nova.ui.screen.appprofile.AppProfileScreen
import com.sukisu.nova.ui.screen.backgroundcrop.BackgroundCropScreen
import com.sukisu.nova.ui.screen.colorpalette.AdaptiveThemeBuilderScreen
import com.sukisu.nova.ui.screen.colorpalette.ColorPaletteScreen
import com.sukisu.nova.ui.screen.appearanceoverlay.AppearanceOverlayScreen
import com.sukisu.nova.ui.screen.dynamicmanagers.DynamicManagersScreen
import com.sukisu.nova.ui.screen.extensions.ExtensionsScreen
import com.sukisu.nova.ui.screen.extensions.CpuSpoofScreen
import com.sukisu.nova.ui.screen.extensions.VersionSpoofScreen
import com.sukisu.nova.ui.screen.executemoduleaction.ExecuteModuleActionScreen
import com.sukisu.nova.ui.screen.flash.FlashScreen
import com.sukisu.nova.ui.screen.home.HomePager
import com.sukisu.nova.ui.screen.home.ShellPermissionsPager
import com.sukisu.nova.ui.screen.whaleai.WhaleAiScreen
import com.sukisu.nova.ui.screen.home.StatusPager
import com.sukisu.nova.ui.screen.install.InstallScreen
import com.sukisu.nova.ui.screen.kernelmodules.KernelModulesScreen
import com.sukisu.nova.ui.screen.kpm.KpmScreen
import com.sukisu.nova.ui.screen.modulerepo.ModuleRepoDetailScreen
import com.sukisu.nova.ui.screen.modulerepo.ModuleRepoScreen
import com.sukisu.nova.ui.screen.scriptrun.ScriptRunScreen
import com.sukisu.nova.ui.screen.settings.SettingPager
import com.sukisu.nova.ui.screen.settings.SettingsScreenActions
import com.sukisu.nova.ui.screen.settings.SettingPagerMiuix
import com.sukisu.nova.ui.screen.settings.MoreSettingsScreen
import com.sukisu.nova.ui.screen.settings.tools.ToolsScreen
import com.sukisu.nova.ui.screen.sulog.SulogScreen
import com.sukisu.nova.ui.screen.susfs.SuSFSScreen
import com.sukisu.nova.ui.screen.template.AppProfileTemplateScreen
import com.sukisu.nova.ui.screen.templateeditor.TemplateEditorScreen
import com.sukisu.nova.ui.screen.umountmanager.UmountManagerScreen
import com.sukisu.nova.ui.screen.builtinzygisk.BuiltinZygiskScreen
import com.sukisu.nova.ui.theme.AiAssistantMaterialTheme
import com.sukisu.nova.ui.theme.KernelSUTheme
import com.sukisu.nova.ui.theme.LocalColorMode
import com.sukisu.nova.ui.theme.LocalEnableBlur
import com.sukisu.nova.ui.theme.LocalEnableFloatingBottomBar
import com.sukisu.nova.ui.theme.LocalEnableFloatingBottomBarBlur
import com.sukisu.nova.ui.theme.LocalEnableNavigationBadge
import com.sukisu.nova.ui.theme.LocalEnableProgressiveBlur
import com.sukisu.nova.ui.theme.LocalModuleDescriptionMaxLines
import com.sukisu.nova.ui.util.BackgroundNavTransition
import com.sukisu.nova.ui.util.ImageStorage
import com.sukisu.nova.ui.util.LocaleHelper
import com.sukisu.nova.ui.util.findActivity
import com.sukisu.nova.ui.onboarding.AgreementDialog
import com.sukisu.nova.ui.onboarding.OnboardingScreen
import com.sukisu.nova.ui.onboarding.OnboardingStore
import com.sukisu.nova.ui.util.ThemeTrialManager
import com.sukisu.nova.ui.util.getSuperuserCount
import com.sukisu.nova.ui.util.install
import com.sukisu.nova.ui.util.rememberBlurBackdrop
import com.sukisu.nova.ui.util.rememberContentReady
import com.sukisu.nova.ui.util.rememberShellActivationActive
import com.sukisu.nova.ui.viewmodel.MainActivityViewModel
import com.sukisu.nova.ui.viewmodel.MainPagerConfig
import com.sukisu.nova.ui.viewmodel.SettingsViewModel
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.shader.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerInterceptionMode
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import androidx.core.graphics.drawable.toDrawable
import com.sukisu.nova.R


class MainActivity : ComponentActivity() {
    private val intentChannel = Channel<Intent>(capacity = Channel.BUFFERED)

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    @SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Start backend warm-up immediately; screens only consume its cached
        // StateFlow, so there is no network wait after the splash.
        val backendPrefetchAlreadyStarted = AppStartupPrefetch.isStarted()
        AppStartupPrefetch.start(applicationContext)
        // Reopening the app while the foreground service kept the process alive must
        // still pick up a freshly published announcement.
        if (backendPrefetchAlreadyStarted) AppStartupPrefetch.refreshAnnouncement(applicationContext)
        if (ThemeTrialManager.isActive(this)) {
            ViewModelProvider(this)[SettingsViewModel::class.java]
                .restoreThemeTrial(this, taskId)
        } else {
            ThemeTrialManager.cleanupOrphan(this)
        }

        if (savedInstanceState == null) intent?.let { intentChannel.trySend(it) }

        setContent {
            val viewModel = viewModel<MainActivityViewModel>()
            val settingsViewModel = viewModel<SettingsViewModel>()
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val selectedMainPage by viewModel.selectedMainPage.collectAsStateWithLifecycle()
            val appSettings = uiState.appSettings
            var localUiMode by remember { mutableStateOf<UiMode?>(null) }
            val uiMode = localUiMode ?: uiState.uiMode
            val darkMode = appSettings.colorMode.isDark || (appSettings.colorMode.isSystem && isSystemInDarkTheme())
            val hostContext = LocalContext.current
            LaunchedEffect(Unit) {
                UpdateServerMonitor.start(hostContext.applicationContext)
            }
            var onboardingCompleted by remember { mutableStateOf(OnboardingStore.isCompleted(hostContext)) }
            var agreementAccepted by remember { mutableStateOf(OnboardingStore.isAgreementAccepted(hostContext)) }

            // Pick up launcher wallpaper changes while the "use system wallpaper" option is on.
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemWallpaper()
                // Also covers a mode change that happened while the app was in the background.
                viewModel.syncAdaptiveTheme(darkMode)
            }

            // Adaptive theme packages carry a light and a dark half; swap them with the effective
            // light/dark mode (system-following or a forced app mode).
            LaunchedEffect(darkMode) {
                viewModel.syncAdaptiveTheme(darkMode)
            }

            DisposableEffect(darkMode) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkMode },
                    navigationBarStyle = SystemBarStyle.auto(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT
                    ) { darkMode },
                )
                window.isNavigationBarContrastEnforced = false
                onDispose { }
            }

            LaunchedEffect(darkMode) {
                window.setBackgroundDrawable(
                    getColor(if (darkMode) android.R.color.background_dark else android.R.color.background_light).toDrawable()
                )
            }

            val navigator = rememberNavigator(Route.Main)
            val context = LocalContext.current
            val activityIntent = hostContext.findActivity()?.intent
            LaunchedEffect(Unit) {
                when (activityIntent?.getStringExtra("saltfish_route")) {
                    "pc_code" -> {
                        activityIntent.removeExtra("saltfish_route")
                        navigator.push(Route.PcCodeGuide)
                    }
                    "pc_tool" -> {
                        activityIntent.removeExtra("saltfish_route")
                        navigator.push(Route.PcToolGuide)
                    }
                }
            }
            val uriHandler = LocalUriHandler.current
            val systemDensity = LocalDensity.current
            val density = remember(systemDensity, uiState.pageScale) {
                Density(systemDensity.density * uiState.pageScale, systemDensity.fontScale)
            }
            // Bars sample the page backdrop, which is transparent wherever the page paints nothing.
            // Blurring that reads as black, so over a custom background they also need the wallpaper:
            // capture it here, where only the background image is drawn, and combine it underneath.
            val appBackgroundBackdrop = rememberLayerBackdrop()
            // The progressive blur covers both shells and works regardless of the plain bar blur.
            val progressiveBlurActive = uiState.enableProgressiveBlur && isRuntimeShaderSupported()
            val captureAppBackground = uiState.customBackgroundUri.isNotEmpty() &&
                ((uiMode == UiMode.Miuix && uiState.enableBlur) || progressiveBlurActive)

            val themedAppSettings = remember(appSettings, uiState.keyColorOverride) {
                uiState.keyColorOverride?.let { appSettings.copy(keyColor = it) } ?: appSettings
            }
            CompositionLocalProvider(
                LocalUriHandler provides object : UriHandler {
                    override fun openUri(uri: String) {
                        try {
                            uriHandler.openUri(uri)
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(context, R.string.external_link_open_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                LocalNavigator provides navigator,
                LocalDensity provides density,
                LocalColorMode provides appSettings.colorMode.value,
                LocalAppSettings provides themedAppSettings,
                LocalEnableBlur provides uiState.enableBlur,
                LocalEnableProgressiveBlur provides uiState.enableProgressiveBlur,
                LocalEnableFloatingBottomBar provides uiState.enableFloatingBottomBar,
                LocalEnableFloatingBottomBarBlur provides uiState.enableFloatingBottomBarBlur,
                LocalEnableNavigationBadge provides uiState.enableNavigationBadge,
                LocalModuleDescriptionMaxLines provides uiState.moduleDescriptionMaxLines,
                LocalBackgroundImagePath provides uiState.customBackgroundUri,
                LocalAppBackgroundBackdrop provides appBackgroundBackdrop.takeIf { captureAppBackground },
                LocalCardBackgroundAlpha provides (uiState.cardBackgroundAlphaPercent / 100f),
                LocalUiMode provides uiMode,
                LocalCustomTexts provides uiState.customTexts,
            ) {
                KernelSUTheme(appSettings = themedAppSettings, uiMode = uiMode) {
                    if (!onboardingCompleted) {
                        OnboardingScreen(
                            initialLanguage = LocaleHelper.getCurrentLanguage(hostContext).ifEmpty {
                                val locale = java.util.Locale.getDefault()
                                if (locale.language.equals("zh", ignoreCase = true)) {
                                    if (locale.country.equals("TW", ignoreCase = true)) "zh-TW" else "zh-CN"
                                } else {
                                    "en"
                                }
                            },
                            initialUiMode = uiState.uiMode.value,
                            onFinished = { language, selectedUiMode ->
                                val previousLanguage = LocaleHelper.getCurrentLanguage(hostContext)
                                settingsViewModel.setUiMode(selectedUiMode)
                                localUiMode = UiMode.fromValue(selectedUiMode)
                                OnboardingStore.markCompleted(hostContext)
                                onboardingCompleted = true
                                val languageChanged = language != previousLanguage
                                LocaleHelper.setLanguage(hostContext, language)
                                val activity = hostContext.findActivity()
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !languageChanged) {
                                    activity?.recreate()
                                }
                            },
                        )
                    } else {
                    IntentDispatcher(intentChannel = intentChannel)
                    val swipeDismiss = if (uiState.enableSwipeDismiss) {
                        if (LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl) {
                            NavSwipeDirection.RightToLeft
                        } else {
                            NavSwipeDirection.LeftToRight
                        }
                    } else {
                        NavSwipeDirection.None
                    }
                    val flashRoute = navigator.current() as? Route.Flash
                    var flashBackEnabled by remember(flashRoute) { mutableStateOf(false) }
                    val scriptRunRoute = navigator.current() as? Route.ScriptRun
                    var scriptRunBackEnabled by remember(scriptRunRoute) { mutableStateOf(true) }
                    // Read here, not inside the NavDisplay builder: NavDisplay only rebuilds its entries
                    // (and their swipeDismiss) when the builder lambda changes, so it must capture the value.
                    val scriptRunSwipeDismiss = if (scriptRunBackEnabled) swipeDismiss else NavSwipeDirection.None
                    val mainScreenEntry = @Composable {
                        MainScreen(
                            initialPage = selectedMainPage,
                            pagerInterceptionMode = uiState.pagerInterceptionMode,
                            onPageChanged = viewModel::setSelectedMainPage,
                        )
                    }

                    val navDisplay = @Composable {
                        val backgroundActive = uiState.customBackgroundUri.isNotEmpty()
                        NavDisplay(
                            backStack = navigator.backStack,
                            transition = if (backgroundActive) {
                                BackgroundNavTransition
                            } else {
                                NavTransitions.MiuixDefault
                            },
                            effects = NavDisplayEffects(
                                cornerClipRadius = rememberNavSystemCornerRadius(),
                                // The dim scrim sits under the top destination even when idle; an
                                // opaque page hid it, but a transparent one would stay darkened.
                                dimAmount = if (backgroundActive) 0f else 0.5f,
                            ),
                            onBack = {
                                when (val top = navigator.current()) {
                                    is Route.TemplateEditor -> {
                                        if (!top.readOnly) {
                                            navigator.setResult("template_edit", true)
                                        } else {
                                            navigator.pop()
                                        }
                                    }

                                    else -> navigator.pop()
                                }
                            }) {
                            entry<Route.Main>(swipeDismiss = swipeDismiss) { mainScreenEntry() }
                            entry<Route.About>(swipeDismiss = swipeDismiss) { AboutScreen() }
                            entry<Route.Donation>(swipeDismiss = swipeDismiss) { DonationScreen(onBack = { navigator.pop() }) }
                            entry<CommandStoreRoute>(swipeDismiss = swipeDismiss) { CommandStoreScreen(onBack = { navigator.pop() }) }
                            entry<Route.PerformanceBoost>(swipeDismiss = swipeDismiss) { PerformanceBoostScreen(onBack = { navigator.pop() }) }
                            entry<Route.AnimationSpeed>(swipeDismiss = swipeDismiss) { AnimationSpeedScreen(onBack = { navigator.pop() }) }
                            entry<Route.DisplayScale>(swipeDismiss = swipeDismiss) { DisplayScaleScreen(onBack = { navigator.pop() }) }
                            entry<Route.LiveFps>(swipeDismiss = swipeDismiss) { LiveFpsScreen(onBack = { navigator.pop() }) }
                            entry<Route.GameHighPerformance>(swipeDismiss = swipeDismiss) { GameHighPerformanceScreen(onBack = { navigator.pop() }) }
                            entry<Route.PcCodeGuide>(swipeDismiss = swipeDismiss) { PcDebugGuideScreen(toolMode = false, onBack = { navigator.pop() }) }
                            entry<Route.PcToolGuide>(swipeDismiss = swipeDismiss) { PcDebugGuideScreen(toolMode = true, onBack = { navigator.pop() }) }
                            entry<Route.MoreSettings>(swipeDismiss = swipeDismiss) {
                                MoreSettingsScreen(
                                    onBack = { navigator.pop() },
                                    onOpenRepository = {
                                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/zoop0/Saltfish-Shell"))) }
                                    },
                                    onJoinGroup = {
                                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://qm.qq.com/cgi-bin/qm/qr?group_code=832577003"))) }
                                    },
                                    onOpenAbout = { navigator.push(Route.About) },
                                )
                            }
                            entry<Route.XianyuRoot>(swipeDismiss = swipeDismiss) {
                                XianyuTempRootScreen(
                                    onBack = { navigator.pop() },
                                    onStartTerminal = { script ->
                                        XianyuRootSession.pendingScript = script
                                        navigator.pop()
                                        navigator.push(Route.Terminal)
                                    },
                                )
                            }
                            entry<Route.Sulog>(swipeDismiss = swipeDismiss) { SulogScreen() }
                            entry<Route.ColorPalette>(swipeDismiss = swipeDismiss) { key -> ColorPaletteScreen(key.section, key.importUri) }
                            entry<Route.AppearanceOverlay>(swipeDismiss = swipeDismiss) {
                                AppearanceOverlayScreen(onBack = { navigator.pop() })
                            }
                            entry<Route.CustomTexts>(swipeDismiss = swipeDismiss) { CustomTextScreen() }
                            entry<Route.ThemeStore>(swipeDismiss = swipeDismiss) { key ->
                                MaterialExpressivePalette {
                                    ThemeStoreScreen(initialThemeId = key.themeId, initialSourceBaseUrl = key.sourceBaseUrl)
                                }
                            }
                            entry<Route.ThemeStoreAdaptiveUpload>(swipeDismiss = swipeDismiss) {
                                MaterialExpressivePalette {
                                    ThemeStoreScreen(startAdaptiveUpload = true)
                                }
                            }
                            entry<Route.ThemeStoreCurrentUpload>(swipeDismiss = swipeDismiss) {
                                MaterialExpressivePalette {
                                    ThemeStoreScreen(startCurrentUpload = true)
                                }
                            }
                            entry<Route.ThemeStoreSources>(swipeDismiss = swipeDismiss) {
                                MaterialExpressivePalette { ThemeStoreSourcesScreen() }
                            }
                            entry<Route.ThemeAccount>(swipeDismiss = swipeDismiss) {
                                MaterialExpressivePalette { AccountScreen() }
                            }
                            entry<Route.AdaptiveThemeBuilder>(swipeDismiss = swipeDismiss) {
                                MaterialExpressivePalette { AdaptiveThemeBuilderScreen() }
                            }
                            entry<Route.AppIcon>(swipeDismiss = swipeDismiss) { AppIconScreen() }
                            entry<Route.BackgroundCrop>(swipeDismiss = NavSwipeDirection.None) { key ->
                                BackgroundCropScreen(key.sourcePath)
                            }
                            entry<Route.AppProfileTemplate>(swipeDismiss = swipeDismiss) { AppProfileTemplateScreen() }
                            entry<Route.TemplateEditor>(swipeDismiss = swipeDismiss) { key -> TemplateEditorScreen(key.template, key.readOnly) }
                            entry<Route.AppProfile>(swipeDismiss = swipeDismiss) { key -> AppProfileScreen(key.uid) }
                            entry<Route.ModuleRepo>(swipeDismiss = swipeDismiss) { ModuleRepoScreen() }
                            entry<Route.ModuleRepoDetail>(swipeDismiss = swipeDismiss) { key -> ModuleRepoDetailScreen(key.module) }
                            entry<Route.Install>(swipeDismiss = swipeDismiss) { key -> InstallScreen(preselectedKernelUri = key.preselectedKernelUri) }
                            entry<Route.Flash>(swipeDismiss = if (flashBackEnabled) swipeDismiss else NavSwipeDirection.None) { key ->
                                FlashScreen(
                                    key.flashIt,
                                    onBackEnabledChange = { enabled ->
                                        if (navigator.current() == key) flashBackEnabled = enabled
                                    },
                                )
                            }
                            entry<Route.ExecuteModuleAction>(swipeDismiss = swipeDismiss) { key ->
                                ExecuteModuleActionScreen(
                                    key.moduleId,
                                    key.fromShortcut
                                )
                            }
                            entry<Route.ScriptRun>(swipeDismiss = scriptRunSwipeDismiss) { key ->
                                ScriptRunScreen(
                                    key.arg,
                                    onBackEnabledChange = { enabled ->
                                        if (navigator.current() == key) scriptRunBackEnabled = enabled
                                    },
                                )
                            }
                            entry<Route.Home>(swipeDismiss = swipeDismiss) { mainScreenEntry() }
                            entry<Route.SuperUser>(swipeDismiss = swipeDismiss) { mainScreenEntry() }
                            entry<Route.Module>(swipeDismiss = swipeDismiss) { mainScreenEntry() }
                            entry<Route.Settings>(swipeDismiss = swipeDismiss) { mainScreenEntry() }
                            entry<Route.KernelFlash>(swipeDismiss = swipeDismiss)  { key ->
                                    KernelFlashScreen(
                                        key.kernelUri,
                                        key.selectedSlot,
                                        key.kpmPatchEnabled,
                                        key.kpmUndoPatch
                                    )
                                }
                                entry<Route.Kpm>(swipeDismiss = swipeDismiss)  { KpmScreen() }
                                entry<Route.SuSFS>(swipeDismiss = swipeDismiss)  { key -> SuSFSScreen(key.tab) }
                                entry<Route.Tool>(swipeDismiss = swipeDismiss)  { ToolsScreen() }
                                entry<Route.Terminal>(swipeDismiss = swipeDismiss) {
                                    val startupScript = remember { XianyuRootSession.consumePendingScript() }
                                    TerminalScreen(
                                        onBack = { navigator.pop() },
                                        onOpenCommandStore = { navigator.push(CommandStoreRoute()) },
                                        startupScript = startupScript,
                                    )
                                }
                                entry<Route.WhaleAi>(swipeDismiss = swipeDismiss) { WhaleAiScreen(onBack = { navigator.pop() }) }
                                entry<Route.UmountManager>(swipeDismiss = swipeDismiss)  { UmountManagerScreen() }
                                entry<Route.KernelModules>(swipeDismiss = swipeDismiss)  { KernelModulesScreen() }
                                entry<Route.DynamicManagers>(swipeDismiss = swipeDismiss) { DynamicManagersScreen() }
                                entry<Route.Extensions>(swipeDismiss = swipeDismiss) { ExtensionsScreen() }
                                entry<Route.CpuSpoof>(swipeDismiss = swipeDismiss) { CpuSpoofScreen() }
                                entry<Route.VersionSpoof>(swipeDismiss = swipeDismiss) { VersionSpoofScreen() }
                                entry<Route.BuiltinZygisk>(swipeDismiss = swipeDismiss) { BuiltinZygiskScreen() }
                                entry<Route.AiAssistant>(swipeDismiss = swipeDismiss) {
                                    if (!AiFeatureBridge.isAvailable) {
                                        LaunchedEffect(Unit) { navigator.pop() }
                                    } else {
                                        // The assistant is always MD3; inside the Miuix shell it needs
                                        // the MD3 colour scheme of the current appearance settings.
                                        AiAssistantMaterialTheme {
                                            AiFeatureBridge.ChatScreen(
                                                onClose = {
                                                    if (navigator.current() == Route.AiAssistant) navigator.pop()
                                                },
                                                onOpenSettings = { navigator.push(Route.AiSettings) },
                                                onNavigate = { target ->
                                                    when (target) {
                                                        is ManagerAiTarget.Tab -> {
                                                            viewModel.openMainPage(target.pageIndex, target.section)
                                                            navigator.popUntil { it is Route.Main }
                                                        }

                                                        is ManagerAiTarget.Push -> navigator.navigateTo(target.route)
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                                entry<Route.AiSettings>(swipeDismiss = swipeDismiss) {
                                    if (!AiFeatureBridge.isAvailable) {
                                        LaunchedEffect(Unit) { navigator.pop() }
                                    } else {
                                        AiAssistantMaterialTheme {
                                            AiFeatureBridge.SettingsScreen(
                                                onBack = { navigator.pop() },
                                            )
                                        }
                                    }
                                }
                        }
                    }

                    var appContentReady by remember { mutableStateOf(false) }
                    var splashDismissed by remember { mutableStateOf(false) }
                    var announcementGateFinished by remember { mutableStateOf(false) }

                    SideEffect {
                        if (!appContentReady) appContentReady = true
                    }

                    Box(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        val hasCustomBackground = uiState.customBackgroundUri.isNotEmpty()
                        val backgroundBlurRadius = (
                            ImageStorage.BACKGROUND_BLUR_MAX_RADIUS_DP * uiState.customBackgroundBlurPercent / 100f
                        ).dp
                        val backgroundEffects = themedAppSettings.appearance?.background
                        Crossfade(
                            modifier = if (captureAppBackground) {
                                Modifier.layerBackdrop(appBackgroundBackdrop)
                            } else {
                                Modifier
                            },
                            targetState = uiState.customBackgroundUri to uiState.customBackgroundUpdatedAt,
                            label = "global_background",
                        ) { (path, _) ->
                            if (path.isNotEmpty()) {
                                val context = LocalContext.current
                                val stamp = File(path).lastModified()
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(File(path))
                                        .crossfade(false)
                                        .memoryCacheKey("$path@$stamp")
                                        .diskCacheKey("$path@$stamp")
                                        .build(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(
                                            if (backgroundBlurRadius > 0.dp) {
                                                Modifier.blur(backgroundBlurRadius)
                                            } else {
                                                Modifier
                                            }
                                        )
                                        // Sharpen after a blur would just fight the blur, so only
                                        // apply it while the background is unblurred.
                                        .appearanceImageEffects(
                                            backgroundEffects,
                                            allowSharpen = backgroundBlurRadius <= 0.dp,
                                        )
                                )
                                val scrimPercent = uiState.customBackgroundScrimPercent
                                if (scrimPercent != 0) {
                                    val scrimColor = if (scrimPercent < 0) {
                                        Color.Black.copy(alpha = -scrimPercent / 100f)
                                    } else {
                                        Color.White.copy(alpha = scrimPercent / 100f)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(scrimColor)
                                    )
                                }
                            }
                        }

                        when (uiMode) {
                            UiMode.Material -> androidx.compose.material3.Scaffold(
                                containerColor = if (hasCustomBackground) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer
                            ) { navDisplay() }

                            UiMode.Miuix -> Scaffold(
                                containerColor = if (hasCustomBackground) Color.Transparent else MiuixTheme.colorScheme.surface
                            ) { navDisplay() }
                        }

                        if (!splashDismissed) {
                            SplashScreen(
                                isReady = appContentReady,
                                onDismissed = { splashDismissed = true }
                            )
                        } else {
                            AppAnnouncementGate(
                                enabled = true,
                                onFinished = { announcementGateFinished = true },
                            )
                            if (announcementGateFinished) {
                                AppUpdateGate(enabled = true)
                            }
                        }
                        if (splashDismissed && !agreementAccepted) {
                            AgreementDialog(
                                onAgree = {
                                    OnboardingStore.markAgreementAccepted(hostContext)
                                    agreementAccepted = true
                                },
                                onReject = {
                                    hostContext.findActivity()?.finishAffinity()
                                    android.os.Process.killProcess(android.os.Process.myPid())
                                },
                            )
                        }
                    }
                }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentChannel.trySend(intent)
    }
}

val LocalMainPagerState = staticCompositionLocalOf<MainPagerState> { error("LocalMainPagerState not provided") }

@RequiresApi(Build.VERSION_CODES.Q)
@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@Composable
fun MainScreen(
    initialPage: Int = 0,
    pagerInterceptionMode: Int = PagerInterceptionMode.CrossAxisInterceptor.ordinal,
    onPageChanged: (Int) -> Unit = {},
) {
    val navController = LocalNavigator.current
    val context = LocalContext.current
    val settingsViewModel = viewModel<SettingsViewModel>()
    val settingsUiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val settingsActions = remember(navController, context, settingsViewModel) {
        SettingsScreenActions(
            onSetCheckUpdate = settingsViewModel::setCheckUpdate,
            onSetCheckCiUpdate = settingsViewModel::setCheckCiUpdate,
            onSetCheckModuleUpdate = settingsViewModel::setCheckModuleUpdate,
            onSetAutoDeleteModuleZip = settingsViewModel::setAutoDeleteModuleZip,
            onSetAutoDeleteUpdateApk = settingsViewModel::setAutoDeleteUpdateApk,
            onOpenTheme = { navController.push(Route.ColorPalette()) },
            onOpenThemeStore = { navController.push(Route.ThemeStore()) },
            onResetStoreTheme = { settingsViewModel.resetStoreAppearance(context) },
            onSetUiModeIndex = { index ->
                settingsViewModel.setUiMode(if (index == 0) UiMode.Miuix.value else UiMode.Material.value)
            },
            onOpenProfileTemplate = { navController.push(Route.AppProfileTemplate) },
            onSetLanguage = { tag -> settingsViewModel.setLanguage(context, tag) },
            onSetSuCompatMode = settingsViewModel::setSuCompatMode,
            onSetKernelUmountEnabled = settingsViewModel::setKernelUmountEnabled,
            onSetSelinuxHideEnabled = settingsViewModel::setSelinuxHideEnabled,
            onSetAvcSpoofEnabled = settingsViewModel::setAvcSpoofEnabled,
            onSetMountHideEnabled = settingsViewModel::setMountHideEnabled,
            onSetSulogEnabled = settingsViewModel::setSulogEnabled,
            onSetAdbRootEnabled = settingsViewModel::setAdbRootEnabled,
            onSetShellSuAdbOnlyEnabled = settingsViewModel::setShellSuAdbOnlyEnabled,
            onSetDefaultUmountModules = settingsViewModel::setDefaultUmountModules,
            onSetEnableWebDebugging = settingsViewModel::setEnableWebDebugging,
            onSetAutoJailbreak = settingsViewModel::setAutoJailbreak,
            onSetBuiltinZygisk = settingsViewModel::setBuiltinZygisk,
            onDismissBuiltinZygiskFailure = settingsViewModel::dismissBuiltinZygiskFailure,
            onSetUseSoftReboot = settingsViewModel::setUseSoftReboot,
            onOpenAbout = { navController.push(Route.About) },
            onOpenTools = { navController.push(Route.Tool) },
            onOpenSusfsConfig = { navController.push(Route.SuSFS()) },
            onOpenExtensions = { navController.push(Route.Extensions) },
            onOpenBuiltinZygisk = { navController.push(Route.BuiltinZygisk) },
        )
    }
    val enableBlur = LocalEnableBlur.current
    val enableProgressiveBlur = LocalEnableProgressiveBlur.current
    val enableFloatingBottomBar = LocalEnableFloatingBottomBar.current
    val enableFloatingBottomBarBlur = LocalEnableFloatingBottomBarBlur.current
    val useNavigationRail = useNavigationRail(enableFloatingBottomBar)
    val pagerState = rememberPagerState(initialPage = initialPage, pageCount = { MainPagerConfig.PAGE_COUNT })
    val mainPagerState = rememberMainPagerState(
        pagerState = pagerState,
        animatePageChanges = !useNavigationRail,
    )
    // The AI assistant can request a tab from outside MainScreen; follow the
    // selected page when it changes without a pager gesture.
    LaunchedEffect(initialPage) {
        if (pagerState.currentPage != initialPage) {
            mainPagerState.animateToPage(initialPage)
        }
    }
    val pagerMode = PagerInterceptionMode.entries.getOrElse(pagerInterceptionMode) {
        PagerInterceptionMode.Native
    }
    val interceptPagerGestures = pagerMode == PagerInterceptionMode.CrossAxisInterceptor
    val userScrollEnabled = true
    val navigationBadge = NavigationBadgeState()
    val uiMode = LocalUiMode.current
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val cardAlpha = LocalCardBackgroundAlpha.current
    val surfaceColor = when (uiMode) {
        UiMode.Material -> MaterialTheme.colorScheme.surfaceContainer // Matches the Material page background behind the glass bar
        UiMode.Miuix -> MiuixTheme.colorScheme.surface
    }
    // This backdrop only feeds the standard Miuix navigation bar. The floating bars use
    // `backdrop` for their liquid glass or progressive band, so the pager is only recorded into
    // a full-screen layer when one of those readers is active.
    val needsStandardMiuixBarBackdrop = uiMode == UiMode.Miuix && !enableFloatingBottomBar &&
        !useNavigationRail
    val blurBackdrop = rememberBlurBackdrop(
        enableBlur = enableBlur && needsStandardMiuixBarBackdrop,
        allowProgressive = needsStandardMiuixBarBackdrop,
    )
    // The floating pills (Material bar, Miuix floating bar) sample this pager layer for their
    // liquid glass and/or progressive blur. Rail layouts show no bottom bar at all.
    val needsBottomBarBackdrop = !useNavigationRail &&
        (uiMode == UiMode.Material || enableFloatingBottomBar) &&
        (enableFloatingBottomBarBlur || enableProgressiveBlur)

    val backdrop = rememberLayerBackdrop {
        if (!hasCustomBackground) {
            drawRect(surfaceColor)
        } else {
            drawRect(surfaceColor.copy(alpha = cardAlpha))
        }
        drawContent()
    }

    val settledPage = mainPagerState.pagerState.settledPage
    LaunchedEffect(settledPage) {
        onPageChanged(settledPage)
    }

    val currentPage = mainPagerState.pagerState.currentPage
    val shellActive = rememberShellActivationActive()
    LaunchedEffect(currentPage) {
        mainPagerState.syncPage()
    }
    // Shell 权限 is unreachable while Shell is inactive: both the bottom tab and any
    // swipe/saved-page landing are sent back to Home instead of exposing permission controls.
    // Use settledPage (not the transient currentPage) — animating from Home to Status/Settings
    // passes over page 1, and reading currentPage there incorrectly bounced those tabs back.
    LaunchedEffect(settledPage, shellActive) {
        if (settledPage == 1 && !shellActive) {
            mainPagerState.animateToPage(0)
        }
    }

    MainScreenBackHandler(mainPagerState, navController)

    CompositionLocalProvider(
        LocalMainPagerState provides mainPagerState
    ) {
        val contentReady = rememberContentReady()
        val pagerContent = @Composable { bottomInnerPadding: Dp ->
            Box(modifier = if (blurBackdrop != null) Modifier.layerBackdrop(blurBackdrop) else Modifier) {
                HorizontalPager(
                    modifier = Modifier
                        .pagerGestureOverride(
                            pagerState = mainPagerState.pagerState,
                            mode = pagerMode,
                            enabled = userScrollEnabled,
                        )
                        // Material always floats its bar, so only the glass/progressive band matters there.
                        .then(if (needsBottomBarBackdrop) Modifier.layerBackdrop(backdrop) else Modifier),
                    state = mainPagerState.pagerState,
                    beyondViewportPageCount = if (contentReady) 3 else 0,
                    overscrollEffect = null,
                    userScrollEnabled = userScrollEnabled && !interceptPagerGestures,
                    pageNestedScrollConnection = if (interceptPagerGestures) {
                        PagerGestureNestedScrollConnection
                    } else {
                        pageNestedScrollConnection(
                            state = mainPagerState.pagerState,
                            orientation = androidx.compose.foundation.gestures.Orientation.Horizontal,
                        )
                    },
                    flingBehavior = flingBehavior(
                        state = mainPagerState.pagerState,
                        snapAnimationSpec = PagerNavigationSpringSpec,
                    ),
                ) { page ->
                    val isCurrentPage = page == settledPage
                    when (page) {
                        0 -> if (contentReady || isCurrentPage) HomePager(navController, bottomInnerPadding, isCurrentPage)
                        1 -> if (contentReady || isCurrentPage) ShellPermissionsPager(navController, bottomInnerPadding, isCurrentPage)
                        2 -> if (contentReady || isCurrentPage) StatusPager(navController, bottomInnerPadding, isCurrentPage)
                        3 -> if (contentReady || isCurrentPage) {
                            if (uiMode == UiMode.Miuix) {
                                SettingPagerMiuix(settingsUiState, settingsActions, bottomInnerPadding)
                            } else {
                                SettingPager(navController, bottomInnerPadding, isCurrentPage)
                            }
                        }
                    }
                }
            }
        }

        if (useNavigationRail) {
            val startInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Start)
            val navBarBottomPadding = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()

            when (uiMode) {
                UiMode.Material -> androidx.compose.material3.Scaffold(
                    containerColor = if (hasCustomBackground) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer
                ) {
                    Row {
                        SideRail(navigationBadge)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .consumeWindowInsets(startInsets)
                        ) {
                            pagerContent(navBarBottomPadding)
                        }
                    }
                }

                UiMode.Miuix -> Scaffold(
                    containerColor = if (hasCustomBackground) Color.Transparent else MiuixTheme.colorScheme.surface
                ) { _ ->
                    Row {
                        SideRail(navigationBadge)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .consumeWindowInsets(startInsets)
                        ) {
                            pagerContent(navBarBottomPadding)
                        }
                    }
                }
            }
        } else {
            val bottomBar = @Composable {
                Box(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    BottomBar(
                        blurBackdrop = blurBackdrop,
                        backdrop = backdrop,
                        navigationBadge = navigationBadge,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }

            when (uiMode) {
                UiMode.Material -> androidx.compose.material3.Scaffold(
                    bottomBar = bottomBar,
                    containerColor = if (hasCustomBackground) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer
                ) { innerPadding ->
                    pagerContent(innerPadding.calculateBottomPadding())
                }

                UiMode.Miuix -> Scaffold(
                    bottomBar = bottomBar,
                    containerColor = if (hasCustomBackground) Color.Transparent else MiuixTheme.colorScheme.surface
                ) { innerPadding ->
                    pagerContent(innerPadding.calculateBottomPadding())
                }
            }
        }
    }
}

@Composable
private fun MainScreenBackHandler(
    mainState: MainPagerState,
    navController: Navigator,
) {
    val isPagerBackHandlerEnabled by remember {
        derivedStateOf {
            navController.current() is Route.Main && navController.backStackSize() == 1 && mainState.selectedPage != 0
        }
    }

    val navEventState = rememberNavigationEventState(NavigationEventInfo.None)

    NavigationBackHandler(
        state = navEventState,
        isBackEnabled = isPagerBackHandlerEnabled,
        onBackCompleted = {
            mainState.animateToPage(0)
        }
    )
}
