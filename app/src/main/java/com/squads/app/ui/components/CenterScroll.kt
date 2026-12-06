package com.squads.app.ui.components

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.withFrameNanos

/**
 * Scrolls so the item at [index] sits in the middle of the visible area, inside the content
 * padding. An item taller than that area is lined up with its far edge, so its beginning shows.
 */
suspend fun LazyListState.animateScrollToCenter(index: Int) {
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) {
        scrollToItem(index)
        // The layout info only reflects the jump after the next frame.
        withFrameNanos { }
    }
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    // Item offsets start after the leading padding, so the visible area runs from 0 to here.
    val visibleEnd = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    val delta =
        if (item.size >= visibleEnd) {
            item.offset + item.size - visibleEnd
        } else {
            item.offset + item.size / 2 - visibleEnd / 2
        }
    animateScrollBy(delta.toFloat())
}
