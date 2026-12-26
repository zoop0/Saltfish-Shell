package com.sukisu.nova.ui.component.bottombar

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text

/**
 * Fourth bottom-navigation style from the reference library: a floating frosted
 * capsule dock with a circular frosted "lens" bubble behind the selected tab.
 *
 * It is drawn with ordinary Compose gradients/borders so Android 10+ and OEM
 * skins without RenderEffect support still get the full lens motion.
 */
data class FrostedLensTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val iconPath: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
fun FrostedLensBottomBar(
    tabs: List<FrostedLensTab>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    containerColor: Color,
    contentColor: Color,
    accentColor: Color,
    isDark: Boolean = false,
) {
    if (tabs.isEmpty()) return
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomPadding = if (navBottom > 0.dp) navBottom + 8.dp else 22.dp
    val dockShape = RoundedCornerShape(36.dp)
    val dockBorder = Color.White.copy(alpha = if (isDark) 0.22f else 0.72f)
    val dockBrush = Brush.verticalGradient(
        listOf(
            containerColor.copy(alpha = if (isDark) 0.76f else 0.74f),
            containerColor.copy(alpha = if (isDark) 0.60f else 0.52f),
        ),
    )
    val lensBrush = Brush.radialGradient(
        listOf(
            Color.White.copy(alpha = if (isDark) 0.30f else 0.88f),
            Color.White.copy(alpha = if (isDark) 0.13f else 0.55f),
        ),
    )
    val lensBorder = Color.White.copy(alpha = if (isDark) 0.34f else 0.90f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.systemBars.union(WindowInsets.displayCutout).only(
                    WindowInsetsSides.Horizontal,
                ),
            )
            .padding(horizontal = 18.dp)
            .padding(bottom = bottomPadding),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val cellWidth = maxWidth / tabs.size
            val lensSize = 64.dp
            val dockHeight = 68.dp
            val lensOffset by animateDpAsState(
                targetValue = cellWidth * selectedIndex + (cellWidth - lensSize) / 2,
                animationSpec = spring(dampingRatio = 0.76f, stiffness = 420f),
                label = "frosted_lens_offset",
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dockHeight)
                    .shadow(
                        elevation = 18.dp,
                        shape = dockShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.42f else 0.18f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.42f else 0.18f),
                    )
                    .clip(dockShape)
                    .background(dockBrush, dockShape)
                    .border(1.dp, dockBorder, dockShape),
            )

            // Frosted circular lens; it slides between tabs with a spring and sits behind the icon.
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = lensOffset, top = 2.dp)
                    .size(lensSize)
                    .shadow(
                        elevation = 8.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = 0.16f),
                        spotColor = Color.Black.copy(alpha = 0.16f),
                    )
                    .clip(CircleShape)
                    .background(lensBrush, CircleShape)
                    .border(1.dp, lensBorder, CircleShape),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dockHeight)
                    .selectableGroup(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = index == selectedIndex
                    Column(
                        modifier = Modifier
                            .width(cellWidth)
                            .height(dockHeight)
                            .alpha(if (tab.enabled) 1f else 0.38f)
                            .selectable(
                                selected = selected,
                                enabled = tab.enabled,
                                role = Role.Tab,
                                onClick = tab.onClick,
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        BottomBarIconContent(
                            icon = if (selected) tab.selectedIcon else tab.unselectedIcon,
                            iconPath = tab.iconPath,
                            contentDescription = tab.label,
                            tint = if (selected) contentColor else contentColor.copy(alpha = 0.70f),
                            size = 24.dp,
                        )
                        if (selected) {
                            Text(
                                text = tab.label,
                                color = accentColor,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 1.dp, start = 3.dp, end = 3.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}