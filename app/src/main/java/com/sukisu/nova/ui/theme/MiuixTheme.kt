package com.sukisu.nova.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowInsetsControllerCompat
import com.materialkolor.dynamiccolor.ColorSpec
import com.sukisu.nova.ui.webui.MonetColorsProvider
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeColorSpec
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle

@Composable
fun MiuixKernelSUTheme(
    appSettings: AppSettings,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val systemDarkTheme = isSystemInDarkTheme()
    val darkTheme = appSettings.colorMode.isDark || (appSettings.colorMode.isSystem && systemDarkTheme)
    val colorStyle = appSettings.paletteStyle
    val colorSpec = appSettings.colorSpec

    val miuixPaletteStyle = try {
        ThemePaletteStyle.valueOf(colorStyle.name)
    } catch (_: Exception) {
        ThemePaletteStyle.TonalSpot
    }

    val miuixColorSpec = if (colorSpec.effectiveFor(colorStyle) == ColorSpec.SpecVersion.SPEC_2025) {
        ThemeColorSpec.Spec2025
    } else {
        ThemeColorSpec.Spec2021
    }

    val resolvedKeyColor: Color? = when {
        appSettings.keyColor != 0 -> Color(appSettings.keyColor)
        appSettings.colorMode.isMonet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context).primary
            else dynamicLightColorScheme(context).primary

        // No system dynamic colors before Android 12.
        appSettings.colorMode.isMonet -> FallbackSeedColor

        else -> null
    }

    val controller = ThemeController(
        when (appSettings.colorMode) {
            ColorMode.SYSTEM -> ColorSchemeMode.System
            ColorMode.LIGHT -> ColorSchemeMode.Light
            ColorMode.DARK -> ColorSchemeMode.Dark
            ColorMode.MONET_SYSTEM -> ColorSchemeMode.MonetSystem
            ColorMode.MONET_LIGHT -> ColorSchemeMode.MonetLight
            ColorMode.MONET_DARK, ColorMode.DARK_AMOLED -> ColorSchemeMode.MonetDark
        },
        keyColor = resolvedKeyColor,
        isDark = darkTheme,
        paletteStyle = miuixPaletteStyle,
        colorSpec = miuixColorSpec,
    )

    MiuixTheme(
        controller = controller,
        content = {
            LaunchedEffect(darkTheme) {
                val window = (context as? Activity)?.window ?: return@LaunchedEffect
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            val baseColors = MiuixTheme.colorScheme
            val hasCustomBackground = LocalBackgroundImagePath.current.isNotEmpty()
            // Miuix mutes disabled text to ~38% alpha. Over a translucent card on top of a
            // custom background that is barely legible, so keep the disabled look but raise
            // the contrast.
            //
            // Always hand a fresh Colors instance to the nested theme. MiuixTheme() copies into
            // a remembered Colors object and a remembered snapshot here would keep the palette
            // from before a light/dark, key color or monet change (until the app is restarted).
            val readableColors = if (hasCustomBackground) {
                baseColors.copy(
                    disabledOnSurface = baseColors.onSurface.copy(alpha = 0.85f),
                    disabledOnSecondary = baseColors.onSecondary.copy(alpha = 0.85f),
                    disabledOnSecondaryVariant = baseColors.onSurface.copy(alpha = 0.85f),
                )
            } else {
                baseColors.copy()
            }
            // Overlay after the background-aware contrast tweak: an explicit theme/user colour
            // always wins. The tokens are resolved once per theme change, not per frame.
            val rawOverlaidColors = readableColors.withAppearance(appSettings.appearance?.colorsFor(darkTheme))
            // Apply the theme package's card opacity to the card container roles only.
            // `surface` is also the window/scaffold/backdrop base: making it translucent put
            // a full-screen 50% white veil *under* every card, so cards stacked on top of it
            // and the wallpaper looked overexposed. Keep `surface` opaque and let only the
            // card containers follow the theme opacity, matching how the theme is previewed.
            val cardAlpha = LocalCardBackgroundAlpha.current.coerceIn(0f, 1f)
            // Keep every themed container on the same opacity whether or not a
            // wallpaper file is present. No fallback to opaque white panels.
            val overlaidColors = rawOverlaidColors.copy(
                surfaceContainer = rawOverlaidColors.surfaceContainer.copy(alpha = cardAlpha),
                surfaceContainerHigh = rawOverlaidColors.surfaceContainerHigh.copy(alpha = cardAlpha),
                surfaceContainerHighest = rawOverlaidColors.surfaceContainerHighest.copy(alpha = cardAlpha),
            )
            // Main/top-bar titles follow the page background: pure black on light
            // pages and pure white on dark pages, even when a store theme carried a
            // text token that clashes with the current mode.
            val titleColor = if (darkTheme) Color.White else Color.Black
            val titleReadableColors = overlaidColors.copy(
                onBackground = titleColor,
                onSurface = titleColor,
            )
            MiuixTheme(titleReadableColors) {
                MonetColorsProvider.UpdateCss()
                // Material 3 pages rendered inside the Miuix shell (home, shell permissions,
                // status, activation, terminal, performance tools...) read MaterialTheme tokens.
                // Derive that scheme from the same theme settings + overlay so a theme applies
                // to the whole UI, not only to the Miuix cards and the background image.
                MaterialExpressivePalette(
                    appSettings = appSettings,
                    translucentSurfaces = true,
                ) {
                    CompositionLocalProvider(
                        LocalContentColor provides MiuixTheme.colorScheme.onBackground,
                        // Avoid the miuix RuntimeShader squircle path (Android 13+);
                        // the plain rounded fallback keeps translucency identical on
                        // every device and avoids shader banding / split backgrounds.
                        LocalSquircleEnabled provides false,
                    ) {
                        content()
                    }
                }
            }
        }
    )
}
