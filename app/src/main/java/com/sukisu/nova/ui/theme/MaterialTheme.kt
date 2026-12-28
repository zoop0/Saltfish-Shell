package com.sukisu.nova.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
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
    // Opacity must be applied *after* the colour overlay: the overlay tokens are opaque and
    // would otherwise overwrite the alpha and make themed cards opaque again.
    val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
    val cardAlpha = LocalCardBackgroundAlpha.current
    val finalScheme = remember(overlaidScheme, translucentSurfaces, hasCustomBackground, cardAlpha) {
        if (!translucentSurfaces || !hasCustomBackground) {
            overlaidScheme
        } else {
            overlaidScheme.withSurfaceOpacity(cardAlpha)
        }
    }
    val readableScheme = remember(finalScheme, darkTheme) {
        val titleColor = if (darkTheme) Color.White else Color.Black
        finalScheme.copy(onSurface = titleColor, onBackground = titleColor)
    }
    MaterialExpressiveTheme(
        colorScheme = readableScheme,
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
    val overlayTokens = appSettings.appearance?.colorsFor(darkTheme)
    // Apply the theme colour overlay first, then the theme store opacity, so every
    // Material 3 surface role stays translucent even when the theme package supplies
    // explicit opaque surface/card colours.
    val overlaidScheme = remember(animatedColorScheme, overlayTokens, hasCustomBackground, cardAlpha) {
        val overlaid = animatedColorScheme.withAppearance(overlayTokens)
        if (hasCustomBackground) overlaid.withSurfaceOpacity(cardAlpha) else overlaid
    }
    val readableScheme = remember(overlaidScheme, darkTheme) {
        val titleColor = if (darkTheme) Color.White else Color.Black
        overlaidScheme.copy(onSurface = titleColor, onBackground = titleColor)
    }

    MaterialExpressiveTheme(
        colorScheme = readableScheme,
        motionScheme = MotionScheme.expressive(),
        shapes = Shapes,
        typography = Typography,
        content = {
            MonetColorsProvider.UpdateCss(readableScheme)
            content()
        }
    )
}

/**
 * Applies the theme-store card opacity to card container roles only.
 *
 * `surface`, `surfaceVariant` and the background roles are also used by full-screen
 * scaffolds/sheets; tinting them made the whole page translucent under the cards, which
 * stacked a second white layer over the wallpaper and looked overexposed. Keeping those
 * roles opaque and translucenting only the card containers matches the theme preview.
 */
private fun ColorScheme.withSurfaceOpacity(alpha: Float): ColorScheme = copy(
    surfaceContainerLow = surfaceContainerLow.copy(alpha = alpha),
    surfaceContainer = surfaceContainer.copy(alpha = alpha),
    // Dialogs/popups use high-emphasis containers; keep them readable without
    // snapping back to a near-opaque white card that makes the page look overexposed.
    surfaceContainerHigh = surfaceContainerHigh.copy(alpha = maxOf(alpha, 0.86f)),
    surfaceContainerHighest = surfaceContainerHighest.copy(alpha = maxOf(alpha, 0.92f)),
)
