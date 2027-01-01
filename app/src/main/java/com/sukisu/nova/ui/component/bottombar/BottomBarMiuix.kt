package com.sukisu.nova.ui.component.bottombar

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cottage
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.sukisu.nova.ui.LocalMainPagerState
import com.sukisu.nova.ui.theme.backgroundAwareColor
import com.sukisu.nova.ui.theme.isInDarkTheme
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.util.rememberShellActivationActive
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun BottomBarMiuix(
    blurBackdrop: LayerBackdrop?,
    backdrop: Backdrop,
    navigationBadge: NavigationBadgeState,
    modifier: Modifier,
    bottomBarStyle: BottomBarStyle = BottomBarStyleRepository.Default,
) {
    val mainState = LocalMainPagerState.current
    val bottomBarIcons = rememberBottomBarIconPaths()
    val shellPermissionsEnabled = rememberShellActivationActive()
    val items = BottomBarDestination.entries.map { destination ->
        Triple(destination, customText(destination.textKey), bottomBarIcons[destination.key])
    }
    val tabs = items.mapIndexed { index, (destination, label, iconPath) ->
        val enabled = index != 1 || shellPermissionsEnabled
        FrostedLensTab(
            label = label,
            selectedIcon = destination.icon,
            unselectedIcon = destination.icon,
            iconPath = iconPath,
            enabled = enabled,
            onClick = {
                if (enabled && mainState.selectedPage != index) mainState.animateToPage(index)
            },
        )
    }
    FrostedLensBottomBar(
        tabs = tabs,
        selectedIndex = mainState.selectedPage,
        modifier = modifier,
        containerColor = backgroundAwareColor(MiuixTheme.colorScheme.surfaceContainer),
        contentColor = MiuixTheme.colorScheme.onSurface,
        accentColor = MiuixTheme.colorScheme.primary,
        isDark = isInDarkTheme(),
        bottomBarStyle = bottomBarStyle,
    )
}

enum class BottomBarDestination(
    val textKey: CustomTextKey,
    val icon: ImageVector,
    val key: String,
) {
    Home(CustomTextKey.PAGE_HOME, Icons.Rounded.Cottage, "home"),
    ShellPermissions(CustomTextKey.PAGE_SUPERUSER, Icons.Rounded.Security, "superuser"),
    Status(CustomTextKey.PAGE_MODULES, Icons.Rounded.Terminal, "module"),
    Setting(CustomTextKey.PAGE_SETTINGS, Icons.Rounded.Settings, "setting"),
}

internal fun navigationBadgeFor(
    index: Int,
    state: NavigationBadgeState,
    floating: Boolean = false,
): (@Composable () -> Unit)? {
    val badge = badgeFor(index, state) ?: return null
    return when (badge.tone) {
        BadgeTone.Alert -> {
            {
                Badge {
                    Text(badge.count.toString())
                }
            }
        }

        BadgeTone.Accent -> {
            {
                Badge(
                    containerColor = if (floating) MiuixTheme.colorScheme.primaryContainer else MiuixTheme.colorScheme.primary,
                    contentColor = if (floating) MiuixTheme.colorScheme.onPrimaryContainer else MiuixTheme.colorScheme.onPrimary,
                ) {
                    Text(badge.count.toString())
                }
            }
        }
    }
}