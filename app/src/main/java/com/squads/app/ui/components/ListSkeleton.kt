package com.squads.app.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Grey placeholder rows (avatar and text lines) shown under the header while a list loads. */
@Composable
fun ListSkeleton(
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    lines: Int = 3,
) {
    val pulse by rememberInfiniteTransition(label = "skeleton").animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    Box(modifier.fillMaxSize().clipToBounds().graphicsLayer { alpha = pulse }) {
        Column(Modifier.wrapContentHeight(align = Alignment.Top, unbounded = true).padding(contentPadding)) {
            repeat(SKELETON_ROWS) { i -> SkeletonRow(SUBJECT_WIDTHS[i % SUBJECT_WIDTHS.size], lines, color) }
        }
    }
}

// Second-line widths as fractions of the row, so the placeholders do not look copy-pasted.
private val SUBJECT_WIDTHS = listOf(0.7f, 0.5f, 0.85f, 0.6f, 0.75f, 0.45f)

private const val SKELETON_ROWS = 14

@Composable
private fun SkeletonRow(
    secondLineWidth: Float,
    lines: Int,
    color: Color,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Bar(widthFraction = 0.35f, height = 14.dp, color = color)
            Spacer(Modifier.height(8.dp))
            Bar(widthFraction = secondLineWidth, height = 12.dp, color = color)
            if (lines > 2) {
                Spacer(Modifier.height(8.dp))
                Bar(widthFraction = 0.95f, height = 10.dp, color = color)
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

/**
 * True while a list should show its skeleton: it is empty and loading, or loading ended a moment
 * ago and the saved rows may still be on their way from the database.
 */
@Composable
fun rememberShowSkeleton(
    isEmpty: Boolean,
    isLoading: Boolean,
): Boolean {
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(isEmpty, isLoading) {
        settled = false
        if (isEmpty && !isLoading) {
            delay(EMPTY_SETTLE_MS)
            settled = true
        }
    }
    return isEmpty && (isLoading || !settled)
}

private const val EMPTY_SETTLE_MS = 100L
