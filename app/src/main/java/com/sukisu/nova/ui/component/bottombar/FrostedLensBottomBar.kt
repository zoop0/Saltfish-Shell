package com.sukisu.nova.ui.component.bottombar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Liquid-glass bottom bar inspired by the reference "fusing glass buttons"
 * motion: a transparent glass capsule dock, and a glass lens that stretches a
 * liquid bridge toward the new tab, snaps, then gently springs back.
 *
 * All effects are drawn with ordinary Compose Path/Canvas primitives, so they
 * work on Android 10+ without RuntimeShader / RenderEffect support.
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
    bottomBarStyle: BottomBarStyle = BottomBarStyleRepository.Default,
) {
    if (tabs.isEmpty()) return
    val festival = bottomBarStyle.isActive
    val showTabs = !festival || bottomBarStyle.showTabs
    val showGreeting = festival && bottomBarStyle.showText && bottomBarStyle.text.isNotBlank()
    val context = LocalContext.current
    val imagePainter = if (festival && bottomBarStyle.hasImage) {
        rememberAsyncImagePainter(
            ImageRequest.Builder(context)
                .data(bottomBarStyle.imageUrl)
                .crossfade(true)
                .build()
        )
    } else {
        null
    }
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomPadding = if (navBottom > 0.dp) navBottom + 8.dp else 22.dp
    val dockShape = RoundedCornerShape(36.dp)
    val dockBorderBrush = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = if (isDark) 0.42f else 0.88f),
            Color.White.copy(alpha = if (isDark) 0.14f else 0.34f),
            Color.White.copy(alpha = if (isDark) 0.32f else 0.72f),
        ),
    )
    val dockBrush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (isDark) 0.15f else 0.44f),
            containerColor.copy(alpha = if (isDark) 0.34f else 0.22f),
            containerColor.copy(alpha = if (isDark) 0.27f else 0.16f),
            Color.White.copy(alpha = if (isDark) 0.10f else 0.24f),
        ),
    )
    val festiveBrush = Brush.verticalGradient(
        listOf(
            Color(0xFF3478F6),
            Color(0xFF1F55C9),
            Color(0xFF143A9A),
        ),
    )
    val festiveBorderBrush = Brush.linearGradient(
        listOf(
            Color(0xFFFFE680).copy(alpha = 0.92f),
            Color.White.copy(alpha = 0.46f),
            Color(0xFFFFD60A).copy(alpha = 0.64f),
        ),
    )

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
            val density = LocalDensity.current
            val cellWidth: Dp = maxWidth / tabs.size
            val stackedGreeting = showGreeting && showTabs
            val dockHeight = if (stackedGreeting) 90.dp else 68.dp
            val tabsHeight = if (stackedGreeting) 58.dp else dockHeight
            val pillWidth = minOf(64.dp, cellWidth * 0.84f)
            val pillHeight = if (stackedGreeting) 46.dp else 54.dp
            val cellWidthPx = with(density) { cellWidth.toPx() }
            val pillWidthPx = with(density) { pillWidth.toPx() }
            val pillHeightPx = with(density) { pillHeight.toPx() }
            val dockHeightPx = with(density) { dockHeight.toPx() }
            val tabsHeightPx = with(density) { tabsHeight.toPx() }

            fun tabCenter(index: Int): Float = cellWidthPx * (index + 0.5f)

            val mainX = remember { Animatable(0f) }
            val merge = remember { Animatable(1f) }
            var tailX by remember { mutableFloatStateOf(0f) }
            var lastCellWidth by remember { mutableFloatStateOf(0f) }

            LaunchedEffect(selectedIndex, cellWidthPx) {
                if (cellWidthPx <= 0f) return@LaunchedEffect
                val target = tabCenter(selectedIndex)
                // First layout / rotation / width change: snap without a jump animation.
                if (lastCellWidth != cellWidthPx) {
                    lastCellWidth = cellWidthPx
                    mainX.snapTo(target)
                    merge.snapTo(1f)
                    tailX = target
                    return@LaunchedEffect
                }
                if (abs(mainX.value - target) < 0.5f) return@LaunchedEffect
                // The previous lens becomes the liquid tail; the main lobe springs
                // toward the new tab (slight overshoot) while the tail retracts.
                tailX = mainX.value
                merge.snapTo(0f)
                coroutineScope {
                    launch {
                        mainX.animateTo(
                            targetValue = target,
                            animationSpec = spring(dampingRatio = 0.58f, stiffness = 390f),
                        )
                    }
                    launch {
                        merge.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
                        )
                    }
                }
                mainX.snapTo(target)
                merge.snapTo(1f)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(dockHeight)
                    .shadow(
                        elevation = 16.dp,
                        shape = dockShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = if (isDark) 0.36f else 0.16f),
                        spotColor = Color.Black.copy(alpha = if (isDark) 0.36f else 0.16f),
                    )
                    .clip(dockShape),
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(if (festival) festiveBrush else dockBrush, dockShape)
                )
                imagePainter?.let { painter ->
                    Image(
                        painter = painter,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                }
                if (festival) {
                    // Keep a gentle blue glass tint over uploaded artwork so the white tab icons stay legible.
                    if (imagePainter != null) {
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color(0xFF1F55C9).copy(alpha = 0.22f),
                                            Color(0xFF143A9A).copy(alpha = 0.36f),
                                        )
                                    )
                                )
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .border(1.15.dp, if (festival) festiveBorderBrush else dockBorderBrush, dockShape)
                )
            }

            if (showGreeting) {
                Text(
                    text = bottomBarStyle.text,
                    color = bottomBarStyle.textColor,
                    fontSize = if (stackedGreeting) 15.sp else 16.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        shadow = Shadow(
                            color = Color.Black.copy(alpha = 0.55f),
                            offset = Offset(0f, 1.5f),
                            blurRadius = 3f,
                        )
                    ),
                    modifier = Modifier
                        .align(if (stackedGreeting) Alignment.TopCenter else Alignment.Center)
                        .padding(horizontal = 14.dp)
                        .padding(top = if (stackedGreeting) 5.dp else 0.dp),
                )
            }

            if (showTabs) Canvas(modifier = Modifier.fillMaxWidth().height(dockHeight)) {
                val cy = if (stackedGreeting) dockHeightPx - tabsHeightPx / 2f else dockHeightPx / 2f
                val mainCx = mainX.value
                val p = merge.value
                val pillHalfW = pillWidthPx / 2f
                val pillHalfH = pillHeightPx / 2f

                fun capsulePath(cx: Float, w: Float, h: Float): Path = Path().apply {
                    addRoundRect(
                        RoundRect(
                            rect = Rect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f),
                            cornerRadius = CornerRadius(h / 2f, h / 2f),
                        ),
                    )
                }

                fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
                    if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
                    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
                    return t * t * (3f - 2f * t)
                }

                fun unionPath(a: Path, b: Path): Path = Path().apply {
                    op(a, b, PathOperation.Union)
                }

                var liquidPath = capsulePath(mainCx, pillWidthPx, pillHeightPx)
                if (p < 1f && tailX > 0f) {
                    // Tail stays full while the lens stretches out, then melts back
                    // into the old tab position and disappears.
                    val tailScale = 1f - smoothstep(0.62f, 1f, p) * 0.88f
                    val tailW = pillWidthPx * tailScale
                    val tailH = pillHeightPx * tailScale
                    if (tailW > 3f) {
                        val tailPath = capsulePath(tailX, tailW, tailH)
                        liquidPath = unionPath(liquidPath, tailPath)

                        val distance = abs(mainCx - tailX)
                        val fusionDistance = pillWidthPx * 2.45f
                        if (distance > 0.5f && distance <= fusionDistance) {
                            // Liquid bridge: thick when the two capsules overlap,
                            // tapering into a thin neck just before it snaps.
                            val gapT = ((distance - pillWidthPx) / (fusionDistance - pillWidthPx)).coerceIn(0f, 1f)
                            val neckHeight = min(tailH, pillHeightPx) * (1f - gapT * 0.78f)
                            val left = min(tailX, mainCx)
                            val right = max(tailX, mainCx)
                            val bridge = Path().apply {
                                addRoundRect(
                                    RoundRect(
                                        rect = Rect(left, cy - neckHeight / 2f, right, cy + neckHeight / 2f),
                                        cornerRadius = CornerRadius(neckHeight / 2f, neckHeight / 2f),
                                    ),
                                )
                            }
                            liquidPath = unionPath(liquidPath, bridge)
                        }
                    }
                }

                // Transparent glass fill: mostly transparent with a bright upper
                // refraction band and a faint accent tint at the bottom.
                val lensBrush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to Color.White.copy(alpha = if (isDark) 0.30f else 0.58f),
                        0.38f to Color.White.copy(alpha = if (isDark) 0.10f else 0.20f),
                        0.72f to accentColor.copy(alpha = if (isDark) 0.16f else 0.08f),
                        1f to Color.White.copy(alpha = if (isDark) 0.18f else 0.32f),
                    ),
                    startY = cy - pillHalfH,
                    endY = cy + pillHalfH,
                )
                drawPath(liquidPath, brush = lensBrush)

                // Diagonal refraction streaks clipped inside the glass shape.
                clipPath(liquidPath, clipOp = ClipOp.Intersect) {
                    val left = mainCx - pillHalfW * 2.4f
                    val right = mainCx + pillHalfW * 2.4f
                    drawLine(
                        color = Color.White.copy(alpha = if (isDark) 0.16f else 0.42f),
                        start = Offset(left, cy + pillHalfH * 0.7f),
                        end = Offset(right, cy - pillHalfH * 0.9f),
                        strokeWidth = 2.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White.copy(alpha = if (isDark) 0.09f else 0.24f),
                        start = Offset(left + pillHalfW * 0.6f, cy + pillHalfH),
                        end = Offset(right - pillHalfW * 0.2f, cy - pillHalfH),
                        strokeWidth = 1.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = accentColor.copy(alpha = if (isDark) 0.18f else 0.10f),
                        start = Offset(left, cy + pillHalfH * 1.5f),
                        end = Offset(right, cy - pillHalfH * 0.2f),
                        strokeWidth = 3.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }

                // Bright glass rim with stronger highlights at both ends.
                val rimBrush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (isDark) 0.68f else 0.96f),
                        Color.White.copy(alpha = if (isDark) 0.22f else 0.46f),
                        Color.White.copy(alpha = if (isDark) 0.52f else 0.86f),
                    ),
                    start = Offset(mainCx - pillHalfW, cy - pillHalfH),
                    end = Offset(mainCx + pillHalfW, cy + pillHalfH),
                )
                drawPath(
                    path = liquidPath,
                    brush = rimBrush,
                    style = Stroke(width = 1.25.dp.toPx()),
                )

                // Thin specular line along the top rim of the dock.
                drawLine(
                    color = Color.White.copy(alpha = if (isDark) 0.32f else 0.66f),
                    start = Offset(26.dp.toPx(), 2.2.dp.toPx()),
                    end = Offset(size.width - 26.dp.toPx(), 2.2.dp.toPx()),
                    strokeWidth = 1.1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = accentColor.copy(alpha = if (isDark) 0.18f else 0.10f),
                    start = Offset(40.dp.toPx(), dockHeightPx - 2.6.dp.toPx()),
                    end = Offset(size.width - 40.dp.toPx(), dockHeightPx - 2.6.dp.toPx()),
                    strokeWidth = 1.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            if (showTabs) Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(tabsHeight)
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
                            tint = if (festival) {
                                if (selected) Color.White else Color.White.copy(alpha = 0.72f)
                            } else {
                                if (selected) contentColor else contentColor.copy(alpha = 0.66f)
                            },
                            size = if (selected) 25.dp else 23.dp,
                        )
                        if (selected) {
                            Text(
                                text = tab.label,
                                color = if (festival) bottomBarStyle.textColor else accentColor,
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
