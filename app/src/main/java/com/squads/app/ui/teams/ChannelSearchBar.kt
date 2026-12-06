package com.squads.app.ui.teams

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.squads.app.data.ChannelMessage
import com.squads.app.ui.components.InPageSearchActions
import com.squads.app.ui.components.InPageSearchField
import com.squads.app.viewmodel.ChannelMatch
import com.squads.app.viewmodel.findChannelMatches

@Stable
class ChannelSearchState(
    openState: MutableState<Boolean>,
    queryState: MutableState<String>,
) {
    var isOpen by openState
    var query by queryState

    // In the order findChannelMatches returns them: the first is the newest.
    var matches by mutableStateOf<List<ChannelMatch>>(emptyList())
        internal set
    var currentMatch by mutableStateOf<ChannelMatch?>(null)
        internal set

    val currentIndex: Int get() = matches.indexOf(currentMatch)

    fun open() {
        isOpen = true
    }

    fun close() {
        isOpen = false
        query = ""
    }

    fun older() {
        if (matches.isEmpty()) return
        currentMatch = matches[(currentIndex + 1).mod(matches.size)]
    }

    fun newer() {
        if (matches.isEmpty()) return
        currentMatch = matches[(currentIndex - 1).mod(matches.size)]
    }
}

/** Search in the open channel. It starts closed again for each channel. */
@Composable
fun rememberChannelSearch(
    channelKey: String,
    threads: List<ChannelMessage>,
): ChannelSearchState {
    val openState = rememberSaveable(channelKey) { mutableStateOf(false) }
    val queryState = rememberSaveable(channelKey) { mutableStateOf("") }
    val state = remember(openState, queryState) { ChannelSearchState(openState, queryState) }

    BackHandler(enabled = state.isOpen) { state.close() }

    val active = state.isOpen && state.query.isNotBlank()
    val matches = remember(threads, state.query, active) { if (active) findChannelMatches(threads, state.query) else emptyList() }
    LaunchedEffect(matches) {
        state.matches = matches
        if (state.currentMatch !in matches) state.currentMatch = matches.firstOrNull()
    }
    return state
}

@Composable
fun ChannelSearchField(search: ChannelSearchState) {
    InPageSearchField(
        query = search.query,
        onQueryChange = { search.query = it },
        placeholder = "Search in channel",
        onSearch = search::older,
    )
}

@Composable
fun ChannelSearchActions(search: ChannelSearchState) {
    if (search.query.isBlank()) return
    val count = search.matches.size
    InPageSearchActions(
        label = if (count > 0) "${search.currentIndex + 1} of $count" else "No matches",
        olderEnabled = count > 1,
        newerEnabled = count > 1,
        onOlder = search::older,
        onNewer = search::newer,
    )
}
