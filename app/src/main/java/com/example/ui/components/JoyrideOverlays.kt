package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.control.CaptionOverlay
import com.example.control.SwipeTrailOverlay
import com.example.control.TapDotOverlay
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.TapBlueDot

/**
 * In-app Compose overlay layer that renders:
 * - A crisp blue dot + animated ripple wherever a tap or long_press happens
 * - A directional blue trail for swipes and scrolls
 * - A 5-second floating caption banner for show_label(text)
 */
@Composable
fun JoyrideOverlayLayer(
    tapDot: TapDotOverlay?,
    swipeTrail: SwipeTrailOverlay?,
    caption: CaptionOverlay?,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        if (tapDot != null) {
            TapDotCanvas(tapDot = tapDot)
        }

        if (swipeTrail != null) {
            SwipeTrailCanvas(trail = swipeTrail)
        }

        AnimatedVisibility(
            visible = caption != null,
            enter = fadeIn(tween(200)) + slideInVertically { it / 2 },
            exit = fadeOut(tween(240)) + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
        ) {
            caption?.let { active ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = ObsidianSurfaceHigh.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, ElectricCyan.copy(alpha = 0.55f)),
                    tonalElevation = 8.dp,
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .testTag("joyride_caption_overlay"),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = ElectricCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = active.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TapDotCanvas(tapDot: TapDotOverlay) {
    val progress = remember(tapDot.id) { Animatable(0f) }

    LaunchedEffect(tapDot.id) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = if (tapDot.isLongPress) 750 else 550,
                easing = FastOutSlowInEasing,
            ),
        )
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .testTag("joyride_tap_dot_overlay"),
    ) {
        val center = Offset(
            x = tapDot.xPx.coerceIn(0f, size.width),
            y = tapDot.yPx.coerceIn(0f, size.height),
        )
        val rippleRadius = (18.dp.toPx()) + (30.dp.toPx() * progress.value)
        val rippleAlpha = (1f - progress.value).coerceIn(0f, 1f) * 0.65f

        drawCircle(
            color = TapBlueDot.copy(alpha = rippleAlpha),
            radius = rippleRadius,
            center = center,
            style = Stroke(width = 3.dp.toPx()),
        )

        drawCircle(
            color = ElectricCyan.copy(alpha = 0.35f),
            radius = 16.dp.toPx(),
            center = center,
        )

        drawCircle(
            color = TapBlueDot,
            radius = 10.dp.toPx(),
            center = center,
        )

        drawCircle(
            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f),
            radius = 3.5.dp.toPx(),
            center = center,
        )
    }
}

@Composable
private fun SwipeTrailCanvas(trail: SwipeTrailOverlay) {
    val progress = remember(trail.id) { Animatable(0f) }

    LaunchedEffect(trail.id) {
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        )
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val start = Offset(
            x = trail.startXPx.coerceIn(0f, size.width),
            y = trail.startYPx.coerceIn(0f, size.height),
        )
        val end = Offset(
            x = trail.endXPx.coerceIn(0f, size.width),
            y = trail.endYPx.coerceIn(0f, size.height),
        )
        val currentEnd = Offset(
            x = start.x + (end.x - start.x) * progress.value,
            y = start.y + (end.y - start.y) * progress.value,
        )

        drawLine(
            color = TapBlueDot.copy(alpha = 0.85f),
            start = start,
            end = currentEnd,
            strokeWidth = 5.dp.toPx(),
            cap = StrokeCap.Round,
        )
        drawCircle(
            color = ElectricCyan,
            radius = 8.dp.toPx(),
            center = currentEnd,
        )
        drawCircle(
            color = ObsidianOutline,
            radius = 5.dp.toPx(),
            center = start,
        )
    }
}
