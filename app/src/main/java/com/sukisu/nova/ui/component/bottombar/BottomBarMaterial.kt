package com.sukisu.nova.ui.component.bottombar

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.sukisu.nova.ui.LocalMainPagerState
import com.sukisu.nova.ui.theme.backgroundAwareColor
import com.sukisu.nova.ui.theme.isInDarkTheme
import com.sukisu.nova.ui.util.CustomTextKey
import com.sukisu.nova.ui.util.customText
import com.sukisu.nova.ui.util.rememberShellActivationActive
import top.yukonga.miuix.kmp.blur.Backdrop

@Composable
fun BottomBarMaterial(
    backdrop: Backdrop,
    navigationBadge: NavigationBadgeState,
    modifier: Modifier = Modifier,
    bottomBarStyle: BottomBarStyle = BottomBarStyleRepository.Default,
) {
    val mainPagerState = LocalMainPagerState.current
    val bottomBarIcons = rememberBottomBarIconPaths()
    val shellPermissionsEnabled = rememberShellActivationActive()
    val items = listOf(
        MaterialNavItem(CustomTextKey.PAGE_HOME, Icons.Filled.Home, Icons.Outlined.Home, bottomBarIcons["home"]),
        MaterialNavItem(CustomTextKey.PAGE_SUPERUSER, Icons.Filled.Shield, Icons.Outlined.Shield, bottomBarIcons["superuser"]),
        MaterialNavItem(CustomTextKey.PAGE_MODULES, Icons.Filled.Terminal, Icons.Outlined.Terminal, bottomBarIcons["module"]),
        MaterialNavItem(CustomTextKey.PAGE_SETTINGS, Icons.Filled.Settings, Icons.Outlined.Settings, bottomBarIcons["setting"]),
    )
    val tabs = items.mapIndexed { index, item ->
        val enabled = index != 1 || shellPermissionsEnabled
        FrostedLensTab(
            label = customText(item.label),
            selectedIcon = item.selectedIcon,
            unselectedIcon = item.unselectedIcon,
            iconPath = item.iconPath,
            enabled = enabled,
            onClick = {
                if (enabled && mainPagerState.selectedPage != index) {
                    mainPagerState.animateToPage(index)
                }
            },
        )
    }
    FrostedLensBottomBar(
        tabs = tabs,
        selectedIndex = mainPagerState.selectedPage,
        modifier = modifier,
        containerColor = backgroundAwareColor(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentColor = MaterialTheme.colorScheme.onSurface,
        accentColor = MaterialTheme.colorScheme.primary,
        isDark = isInDarkTheme(),
        bottomBarStyle = bottomBarStyle,
    )
}

private data class MaterialNavItem(
    val label: CustomTextKey,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val iconPath: String?,
)

@Composable
internal fun NavigationIconWithBadge(
    icon: ImageVector,
    contentDescription: String?,
    badge: NavBadge?,
    iconPath: String? = null,
) {
    if (badge != null) {
        BadgedBox(
            badge = {
                when (badge.tone) {
                    BadgeTone.Alert -> Badge { Text(badge.count.toString()) }
                    BadgeTone.Accent -> Badge(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ) { Text(badge.count.toString()) }
                }
            },
            modifier = Modifier.defaultMinSize(minWidth = 24.dp, minHeight = 24.dp),
        ) {
            BottomBarIconContent(
                icon = icon,
                iconPath = iconPath,
                contentDescription = contentDescription,
                tint = LocalContentColor.current,
                size = 24.dp,
            )
        }
    } else {
        BottomBarIconContent(
            icon = icon,
            iconPath = iconPath,
            contentDescription = contentDescription,
            tint = LocalContentColor.current,
            size = 24.dp,
        )
    }
}