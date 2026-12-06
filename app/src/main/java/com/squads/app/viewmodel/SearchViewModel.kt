package com.squads.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.squads.app.auth.AuthManager
import com.squads.app.data.ChatConversation
import com.squads.app.data.HttpException
import com.squads.app.data.MailApi
import com.squads.app.data.MessageSearchHit
import com.squads.app.data.SearchResult
import com.squads.app.data.SearchResultType
import com.squads.app.data.TeamsApiClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

// Token errors for the search service that the next search would hit again. The app cannot
// complete an extra sign-in step, such as MFA, so interaction_required counts too.
private val REFUSED_SIGN_IN = setOf("invalid_grant", "interaction_required")

@HiltViewModel
class SearchViewModel
    @Inject
    constructor(
        private val api: TeamsApiClient,
        private val mailApi: MailApi,
        private val authManager: AuthManager,
    ) : ViewModel() {
        private val _query = MutableStateFlow("")
        val query: StateFlow<String> = _query

        private val _results = MutableStateFlow<List<SearchResult>>(emptyList())
        val results: StateFlow<List<SearchResult>> = _results

        // True from the first key press until the results are in, so the page never says "No results" too early.
        private val _isSearching = MutableStateFlow(false)
        val isSearching: StateFlow<Boolean> = _isSearching

        private var searchJob: Job? = null
        private var lastSearchQuery: String? = null

        init {
            viewModelScope.launch {
                authManager.onSessionStart().collect {
                    searchJob?.cancel()
                    _query.value = ""
                    _results.value = emptyList()
                    _isSearching.value = false
                    lastSearchQuery = null
                    messageSearchDenied = false
                    messageSearchFailureLogged = false
                }
            }
        }

        // Set once the search service refuses the sign-in, so later searches skip it.
        private var messageSearchDenied = false
        private var messageSearchFailureLogged = false

        // Message search uses a separate service the sign-in may not reach. Any failure
        // hides message results: the rest of the search works as before.
        private suspend fun searchMessages(query: String): List<MessageSearchHit> {
            if (messageSearchDenied) return emptyList()
            return try {
                api.searchChatMessages(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is HttpException && (e.code == 401 || e.code == 403 || e.errorCode in REFUSED_SIGN_IN)) {
                    messageSearchDenied = true
                }
                if (!messageSearchFailureLogged) {
                    messageSearchFailureLogged = true
                    Log.w("SearchViewModel", "Message search failed, hiding message results: ${(e as? HttpException)?.summary ?: e}")
                }
                emptyList()
            }
        }

        fun search(query: String) {
            _query.value = query
            if (query.isBlank()) {
                searchJob?.cancel()
                _results.value = emptyList()
                _isSearching.value = false
                lastSearchQuery = null
                return
            }
            if (query == lastSearchQuery && _results.value.isNotEmpty()) {
                // The results shown are already for this query: drop any search started for a longer one.
                searchJob?.cancel()
                _isSearching.value = false
                return
            }

            searchJob?.cancel()
            _isSearching.value = true
            searchJob =
                viewModelScope.launch {
                    delay(300) // debounce

                    val q = query.lowercase()

                    // Search chats, messages and mail in parallel
                    val chatListDeferred =
                        async {
                            try {
                                api.getUserDetails().first
                            } catch (e: Exception) {
                                Log.w("SearchViewModel", "Chat search failed", e)
                                null
                            }
                        }
                    val chatsDeferred =
                        async {
                            chatListDeferred
                                .await()
                                .orEmpty()
                                .filter {
                                    it.title.lowercase().contains(q) || it.lastMessage.lowercase().contains(q)
                                }.map {
                                    SearchResult(
                                        type = SearchResultType.CHAT,
                                        title = it.title,
                                        subtitle = "Chat",
                                        preview = it.lastMessage,
                                        id = it.id,
                                    )
                                }
                        }

                    val messagesDeferred =
                        async {
                            val hits = searchMessages(query)
                            messageResults(hits, chatListDeferred.await())
                        }

                    val mailDeferred =
                        async {
                            try {
                                mailApi
                                    .searchMail(query)
                                    .map {
                                        SearchResult(
                                            type = SearchResultType.MAIL,
                                            title = it.subject,
                                            subtitle = it.fromName,
                                            preview = it.bodyPreview,
                                            id = it.id,
                                        )
                                    }
                            } catch (e: Exception) {
                                Log.w("SearchViewModel", "Mail search failed", e)
                                emptyList()
                            }
                        }

                    _results.value = chatsDeferred.await() + messagesDeferred.await() + mailDeferred.await()
                    _isSearching.value = false
                    lastSearchQuery = query
                }
        }
    }

// Hits from chats missing from the chat list are left out: the Chats tab could not open them.
// Without a chat list, every hit is kept, with no chat title.
internal fun messageResults(
    hits: List<MessageSearchHit>,
    chats: List<ChatConversation>?,
): List<SearchResult> {
    val titles = chats?.associate { it.id to it.title }
    return hits
        .filter { titles == null || it.chatId in titles }
        .map {
            SearchResult(
                type = SearchResultType.MESSAGE,
                title = it.senderName,
                subtitle = titles?.get(it.chatId) ?: "Chat",
                preview = it.snippet.text,
                id = it.messageId.orEmpty(),
                chatId = it.chatId,
                timestamp = it.timestamp,
                sentAtMillis = it.sentAtMillis,
                previewHighlights = it.snippet.highlights,
            )
        }
}
