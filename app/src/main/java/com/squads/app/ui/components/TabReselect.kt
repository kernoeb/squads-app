package com.squads.app.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter

/** Emits a tab's route when the user taps the tab that is already selected. */
val LocalTabReselects = staticCompositionLocalOf<Flow<NavKey>> { emptyFlow() }

/** Scrolls [listState] back to the top when the tab of [route] is tapped again. */
@Composable
fun ScrollToTopOnTabReselect(
    route: NavKey,
    listState: LazyListState,
) {
    val reselects = LocalTabReselects.current
    LaunchedEffect(reselects, route, listState) {
        reselects.filter { it == route }.collect {
            listState.animateScrollToStart()
        }
    }
}

/**
 * Scrolls back to the first item. Compose can only animate smoothly to an item already laid out:
 * from further away it snaps partway, which shows as two jumps, so it jumps straight there instead.
 */
suspend fun LazyListState.animateScrollToStart() {
    if (layoutInfo.visibleItemsInfo.any { it.index == 0 }) animateScrollToItem(0) else scrollToItem(0)
}
