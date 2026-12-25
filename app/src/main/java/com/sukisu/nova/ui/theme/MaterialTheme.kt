package com.sukisu.nova.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowInsetsControllerCompat
import com.sukisu.nova.ui.LocalUiMode
import com.sukisu.nova.ui.UiMode
import com.sukisu.nova.ui.webui.MonetColorsProvider

/**
 * Wraps assistant entry points that can render inside the Miuix shell. In the
 * Material shell the outer theme already is MD3, so this only adds a nested
 * theme under Miuix rather than re-deriving the palette on every recomposition.
 */
@Composable
fun AiAssistantMaterialTheme(
    uiMode: UiMode = LocalUiMode.current,
    content: @Composable () -> Unit,
) {
    when (uiMode) {
        UiMode.Material -> content()
        UiMode.Miuix -> MaterialExpressivePalette { content() }
    }
}

/**
 * Material 3 Expressive colours for pages that stay MD3 inside the Miuix shell
 * (the AI assistant, theme store and source management). Same pipeline as
 * [MaterialKernelSUTheme] so light/dark, AMOLED, key colour and monet follow the
 * manager's appearance settings, without touching the window bars the outer
 * shell already owns.
 */
@Composable
fun MaterialExpressivePalette(
    appSettings: AppSettings = LocalAppSettings.current ?: ThemeController.getAppSettings(),
    translucentSurfaces: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDarkTheme = isSystemInDarkTheme()
    val darkTheme = appSettings.colorMode.isDark || (appSettings.colorMode.isSystem && systemDarkTheme)
    val colorScheme = rememberKernelSUColorScheme(
        seedColor = if (appSettings.keyColor == 0) Color.Unspecified else Color(appSettings.keyColor),
        isDark = darkTheme,
        isAmoled = appSettings.colorMode.isAmoled,
        paletteStyle = appSettings.paletteStyle,
        colorSpec = appSettings.colorSpec,
    )
    val overlayTokens = appSettings.appearance?.colorsFor(darkTheme)
    val overlaidScheme = remember(colorScheme, overlayTokens) {
        colorScheme.withAppearance(overlayTokens)
    }
    // Pages written with Material 3 components inside the Miuix shell must follow the same
    // theme as the Miuix pages: generated palette + theme-pack colour overlay + card opacity.
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val cardAlpha = LocalCardBackgroundAlpha.current
    val finalScheme = remember(overlaidScheme, translucentSurfaces, hasCustomBackground, cardAlpha) {
        if (!translucentSurfaces || !hasCustomBackground) {
            overlaidScheme
        } else {
            overlaidScheme.copy(
                surface = overlaidScheme.surface.copy(alpha = cardAlpha),
                surfaceDim = overlaidScheme.surfaceDim.copy(alpha = cardAlpha),
                surfaceBright = overlaidScheme.surfaceBright.copy(alpha = cardAlpha),
                surfaceVariant = overlaidScheme.surfaceVariant.copy(alpha = cardAlpha),
                surfaceContainerLowest = overlaidScheme.surfaceContainerLowest.copy(alpha = cardAlpha),
                surfaceContainerLow = overlaidScheme.surfaceContainerLow.copy(alpha = cardAlpha),
                surfaceContainer = overlaidScheme.surfaceContainer.copy(alpha = cardAlpha),
                surfaceContainerHigh = overlaidScheme.surfaceContainerHigh.copy(alpha = cardAlpha),
                surfaceContainerHighest = overlaidScheme.surfaceContainerHighest.copy(alpha = cardAlpha),
            )
        }
    }
    MaterialExpressiveTheme(
        colorScheme = finalScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = Shapes,
        typography = Typography,
        content = content,
    )
}

@Composable
fun MaterialKernelSUTheme(
    appSettings: AppSettings,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDarkTheme = isSystemInDarkTheme()
    val darkTheme = appSettings.colorMode.isDark || (appSettings.colorMode.isSystem && systemDarkTheme)
    val amoledMode = appSettings.colorMode.isAmoled
    val dynamicColor = appSettings.keyColor == 0

    val colorScheme = rememberKernelSUColorScheme(
        seedColor = if (dynamicColor) Color.Unspecified else Color(appSettings.keyColor),
        isDark = darkTheme,
        isAmoled = amoledMode,
        paletteStyle = appSettings.paletteStyle,
        colorSpec = appSettings.colorSpec,
    )

    LaunchedEffect(darkTheme) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }

    val animatedColorScheme = colorScheme.animateAsState()

    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val cardAlpha = LocalCardBackgroundAlpha.current
    // Theme store opacity must reach every Material 3 surface role, not only the
    // three containers used by the home screen. All surface* tokens share the
    // theme's card opacity when a custom background is active, so cards, sheets,
    // search bars and our themed dialogs follow the same transparency.
    val surfaceAwareColorScheme = remember(animatedColorScheme, hasCustomBackground, cardAlpha) {
        if (!hasCustomBackground) {
            animatedColorScheme
        } else {
            animatedColorScheme.copy(
                surface = animatedColorScheme.surface.copy(alpha = cardAlpha),
                surfaceDim = animatedColorScheme.surfaceDim.copy(alpha = cardAlpha),
                surfaceBright = animatedColorScheme.surfaceBright.copy(alpha = cardAlpha),
                surfaceVariant = animatedColorScheme.surfaceVariant.copy(alpha = cardAlpha),
                surfaceContainerLowest = animatedColorScheme.surfaceContainerLowest.copy(alpha = cardAlpha),
                surfaceContainerLow = animatedColorScheme.surfaceContainerLow.copy(alpha = cardAlpha),
                surfaceContainer = animatedColorScheme.surfaceContainer.copy(alpha = cardAlpha),
                surfaceContainerHigh = animatedColorScheme.surfaceContainerHigh.copy(alpha = cardAlpha),
                surfaceContainerHighest = animatedColorScheme.surfaceContainerHighest.copy(alpha = cardAlpha),
            )
        }
    }
    val overlayTokens = appSettings.appearance?.colorsFor(darkTheme)
    val overlaidScheme = remember(surfaceAwareColorScheme, overlayTokens) {
        surfaceAwareColorScheme.withAppearance(overlayTokens)
    }

    MaterialExpressiveTheme(
        colorScheme = overlaidScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = Shapes,
        typography = Typography,
        content = {
            MonetColorsProvider.UpdateCss(overlaidScheme)
            content()
        }
    )
}
