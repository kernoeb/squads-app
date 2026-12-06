package com.squads.app.ui.chats

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.squads.app.data.ChatMessage
import com.squads.app.viewmodel.ChatsViewModel
import com.squads.app.viewmodel.findMatches
import kotlinx.coroutines.delay

private const val SEARCH_DEBOUNCE_MS = 300L

@Stable
class ChatSearchState(
    private val viewModel: ChatsViewModel,
    openState: MutableState<Boolean>,
    queryState: MutableState<String>,
    searchingOlderState: State<Boolean>,
) {
    var isOpen by openState
    var query by queryState
    val searchingOlder by searchingOlderState

    // Newest first, as findMatches returns them.
    var matchIds by mutableStateOf<List<String>>(emptyList())
        internal set
    var currentMatchId by mutableStateOf<String?>(null)
        internal set

    // False until the debounce ends and any load of older pages has started.
    internal var settled by mutableStateOf(false)

    // Set when the user asks for a match older than this one before it is loaded.
    internal var wantOlderThan by mutableStateOf<String?>(null)

    val currentIndex: Int get() = matchIds.indexOf(currentMatchId)

    fun open() {
        isOpen = true
    }

    fun close() {
        isOpen = false
        query = ""
    }

    fun older() {
        val index = currentIndex
        when {
            index in 0 until matchIds.lastIndex -> currentMatchId = matchIds[index + 1]
            viewModel.canLoadOlder() && query.isNotBlank() -> {
                wantOlderThan = currentMatchId
                viewModel.searchOlderMessages(query, wantedMatches = matchIds.size + 1)
            }
            matchIds.size > 1 -> currentMatchId = matchIds.first()
        }
    }

    fun newer() {
        val index = currentIndex
        when {
            index > 0 -> currentMatchId = matchIds[index - 1]
            matchIds.size > 1 -> currentMatchId = matchIds.last()
        }
    }
}

@Composable
fun rememberChatSearch(
    viewModel: ChatsViewModel,
    messages: List<ChatMessage>,
): ChatSearchState {
    val openState = rememberSaveable { mutableStateOf(false) }
    val queryState = rememberSaveable { mutableStateOf("") }
    val searchingOlderState = viewModel.searchingOlder.collectAsState()
    val state = remember(viewModel) { ChatSearchState(viewModel, openState, queryState, searchingOlderState) }

    BackHandler(enabled = state.isOpen) { state.close() }

    val active = state.isOpen && state.query.isNotBlank()
    val matchIds = remember(messages, state.query, active) { if (active) findMatches(messages, state.query) else emptyList() }

    // Declared before the searchingOlder effect: when a load ends, the new match must be taken first.
    LaunchedEffect(matchIds) {
        state.matchIds = matchIds
        val pending = state.wantOlderThan
        val pendingIndex = matchIds.indexOf(pending)
        if (pending != null && pendingIndex in 0 until matchIds.lastIndex) {
            state.currentMatchId = matchIds[pendingIndex + 1]
            state.wantOlderThan = null
        } else if (state.currentMatchId !in matchIds) {
            state.currentMatchId = matchIds.firstOrNull()
        }
    }
    LaunchedEffect(state.searchingOlder) {
        if (!state.searchingOlder) state.wantOlderThan = null
    }
    LaunchedEffect(state.query, state.isOpen) {
        state.settled = false
        state.wantOlderThan = null
        // A load for the previous query would keep the Older button disabled.
        viewModel.searchOlderMessages("")
        if (!active) return@LaunchedEffect
        delay(SEARCH_DEBOUNCE_MS)
        if (findMatches(viewModel.messages.value, state.query).isEmpty()) viewModel.searchOlderMessages(state.query)
        state.settled = true
    }
    DisposableEffect(viewModel) { onDispose { viewModel.searchOlderMessages("") } }
    return state
}

@Composable
fun ChatSearchField(search: ChatSearchState) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    TextField(
        value = search.query,
        onValueChange = { search.query = it },
        modifier = Modifier.focusRequester(focusRequester),
        placeholder = { Text("Search in chat") },
        singleLine = true,
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search.older() }),
    )
}

@Composable
fun ChatSearchActions(search: ChatSearchState) {
    if (search.query.isBlank()) return
    val count = search.matchIds.size
    val label =
        when {
            count > 0 -> "${search.currentIndex + 1} of $count"
            search.searchingOlder || !search.settled -> "Searching…"
            else -> "No matches"
        }
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    IconButton(onClick = search::older, enabled = count > 0 && !search.searchingOlder) {
        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Older match")
    }
    IconButton(onClick = search::newer, enabled = count > 1) {
        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Newer match")
    }
}

// Position of each message in the chat list: a spacer comes first,
// and a date row follows the last message of each day (the list is reversed).
internal fun messageItemIndexes(reversedMessages: List<ChatMessage>): Map<String, Int> {
    val indexes = HashMap<String, Int>(reversedMessages.size)
    var next = 1
    reversedMessages.forEachIndexed { i, msg ->
        indexes[msg.id] = next++
        if (reversedMessages.getOrNull(i + 1)?.timestamp?.toLocalDate() != msg.timestamp.toLocalDate()) next++
    }
    return indexes
}
