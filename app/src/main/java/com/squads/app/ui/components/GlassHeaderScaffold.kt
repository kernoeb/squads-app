package com.squads.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.materials.CupertinoMaterials
import dev.chrisbanes.haze.hazeSource

/**
 * Keeps [header] fixed at the top, over the content that scrolls under it.
 * [content] gets the header height as top padding: give it to a list as contentPadding.
 * The blur fades in while [scrolled] is true, so the header is clear at the top of a list.
 */
@Composable
fun GlassHeaderScaffold(
    header: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
    scrolled: Boolean = false,
    style: HazeBlurStyle = CupertinoMaterials.regular(),
    content: @Composable (PaddingValues) -> Unit,
) {
    val hazeState = remember { HazeState() }
    // The header is measured first, so the content gets its exact height in the same frame.
    SubcomposeLayout(modifier.fillMaxSize()) { constraints ->
        val headerPlaceables =
            subcompose("header") {
                // Stops taps on the header from reaching the rows scrolled under it.
                Box(Modifier.fillMaxWidth().pointerInput(Unit) {}) {
                    GlassBackdrop(hazeState, visible = scrolled, modifier = Modifier.matchParentSize(), style = style)
                    Column(Modifier.fillMaxWidth().statusBarsPadding(), content = header)
                }
            }.map { it.measure(constraints.copy(minHeight = 0)) }
        val headerHeight = headerPlaceables.maxOfOrNull { it.height } ?: 0
        val contentPlaceables =
            subcompose("content") {
                Box(Modifier.fillMaxSize().hazeSource(state = hazeState)) {
                    content(PaddingValues(top = headerHeight.toDp()))
                }
            }.map { it.measure(constraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            contentPlaceables.forEach { it.place(0, 0) }
            headerPlaceables.forEach { it.place(0, 0) }
        }
    }
}

/** A blur of what lies under it, faded in and out with [visible]. Put it behind a bar's content. */
@Composable
fun GlassBackdrop(
    hazeState: HazeState,
    visible: Boolean,
    modifier: Modifier = Modifier,
    style: HazeBlurStyle = CupertinoMaterials.regular(),
) {
    val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(durationMillis = 200), label = "glass")
    Box(
        modifier
            .graphicsLayer { this.alpha = alpha }
            .hazeBlur(input = HazeInput.Backdrop(hazeState), style = style),
    )
}
