package com.squads.app.ui.chats

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Grey placeholder messages, stacked from the bottom like a real chat, shown while the messages load. */
@Composable
fun ChatSkeleton(modifier: Modifier = Modifier) {
    val pulse by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    // Taller than any screen, anchored at the bottom and clipped at the top, so it fills the page.
    Box(modifier.fillMaxSize().clipToBounds().graphicsLayer { alpha = pulse }) {
        Column(
            modifier =
                Modifier
                    .align(Alignment.BottomStart)
                    .wrapContentHeight(align = Alignment.Bottom, unbounded = true)
                    .padding(horizontal = 12.dp, vertical = 16.dp),
        ) {
            repeat(SKELETON_ROWS) { i -> SkeletonMessage(BAR_PATTERNS[i % BAR_PATTERNS.size], color) }
        }
    }
}

// Text bar widths as fractions of the row, so the placeholders do not look copy-pasted.
private val BAR_PATTERNS =
    listOf(
        listOf(0.55f),
        listOf(0.8f, 0.45f),
        listOf(0.35f),
        listOf(0.7f),
        listOf(0.9f, 0.6f),
        listOf(0.4f),
        listOf(0.65f, 0.3f),
    )

private const val SKELETON_ROWS = 20

@Composable
private fun SkeletonMessage(
    bars: List<Float>,
    color: Color,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 1.dp)) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f)) {
            Bar(widthFraction = 0.25f, height = 10.dp, color = color)
            bars.forEach { fraction ->
                Spacer(Modifier.height(6.dp))
                Bar(widthFraction = fraction, height = 12.dp, color = color)
            }
        }
    }
}

@Composable
private fun Bar(
    widthFraction: Float,
    height: Dp,
    color: Color,
) {
    Box(
        Modifier
            .fillMaxWidth(widthFraction)
            .height(height)
            .clip(RoundedCornerShape(4.dp))
            .background(color),
    )
}
