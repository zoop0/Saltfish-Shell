package com.sukisu.nova.ui.component.material

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * Jelly Toggle:
 *  - the thumb slides to the other side on a springy curve (~350 ms),
 *  - mid-flight it stretches horizontally into a capsule, then springs back
 *    into a perfect circle when it reaches the end,
 *  - the track color animates from gray to green.
 */
@Composable
fun JellySwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    @Suppress("UNUSED_PARAMETER") colors: SwitchColors = SwitchDefaults.colors(),
    @Suppress("UNUSED_PARAMETER") thumbContent: (@Composable () -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    trackColorOn: Color = Color(0xFF34C759),
    trackColorOff: Color = Color(0xFF9CA3AF),
    thumbColor: Color = Color.White,
) {
    val fallbackSource = remember { MutableInteractionSource() }
    val source = interactionSource ?: fallbackSource
    val interactive = enabled && onCheckedChange != null

    val trackColor by animateColorAsState(
        targetValue = when {
            !enabled -> (if (checked) trackColorOn else trackColorOff).copy(alpha = 0.42f)
            checked -> trackColorOn
            else -> trackColorOff
        },
        animationSpec = tween(durationMillis = 350),
        label = "jelly_track_color",
    )

    val progress = remember { Animatable(if (checked) 1f else 0f) }
    val stretch = remember { Animatable(0f) }
    var lastTarget by remember { mutableStateOf(checked) }

    LaunchedEffect(checked) {
        if (checked == lastTarget) return@LaunchedEffect
        lastTarget = checked
        // Slide with a spring that slightly overshoots, while the thumb
        // stretches out and springs back to a circle around the midpoint.
        kotlinx.coroutines.coroutineScope {
            launch {
                stretch.snapTo(0f)
                stretch.animateTo(1f, tween(durationMillis = 105))
                stretch.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = 0.42f,
                        stiffness = 320f,
                        visibilityThreshold = 0.001f,
                    ),
                )
            }
            progress.animateTo(
                targetValue = if (checked) 1f else 0f,
                animationSpec = spring(
                    dampingRatio = 0.54f,
                    stiffness = 430f,
                    visibilityThreshold = 0.001f,
                ),
            )
        }
    }

    val trackWidth = 52.dp
    val trackHeight = 28.dp
    val thumbSize = 22.dp
    val inset = 3.dp
    val travel = trackWidth - thumbSize - inset * 2

    Box(
        modifier = modifier
            .size(width = trackWidth, height = trackHeight)
            .clip(RoundedCornerShape(percent = 50))
            .background(trackColor)
            .toggleable(
                value = checked,
                enabled = interactive,
                role = Role.Switch,
                interactionSource = source,
                indication = LocalIndication.current,
                onValueChange = { onCheckedChange?.invoke(it) },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .padding(start = inset)
                .size(thumbSize)
                .graphicsLayer {
                    translationX = travel.toPx() * progress.value
                    // 1 -> stretched capsule (wider, slightly flatter); 0 -> circle.
                    val s = stretch.value
                    scaleX = 1f + 0.62f * s
                    scaleY = 1f - 0.26f * s
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                }
                .background(
                    color = if (enabled) thumbColor else thumbColor.copy(alpha = 0.82f),
                    shape = CircleShape,
                ),
        )
    }
}