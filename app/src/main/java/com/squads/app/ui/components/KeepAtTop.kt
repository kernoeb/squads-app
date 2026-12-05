package com.squads.app.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember

/**
 * Keyed lists keep their first visible row in place when rows are added above it, which hides
 * the new rows behind the header. Call this with the first row's key to stay at the top instead.
 */
@Composable
fun KeepAtTopOnPrepend(
    listState: LazyListState,
    firstKey: Any?,
) {
    val atTop by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0 }
    }
    val wasAtTop = atTop
    val last = remember { LastKey(firstKey) }
    // Runs before the list measures the new rows, so the request wins over the key anchoring.
    SideEffect {
        if (last.key != firstKey) {
            last.key = firstKey
            if (wasAtTop) listState.requestScrollToItem(0)
        }
    }
}

private class LastKey(
    var key: Any?,
)
