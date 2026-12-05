package com.squads.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.squads.app.auth.AuthManager
import com.squads.app.data.MailApi
import com.squads.app.data.SearchResult
import com.squads.app.data.SearchResultType
import com.squads.app.data.TeamsApiClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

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
                }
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

                    // Search chats and mail in parallel
                    val chatsDeferred =
                        async {
                            try {
                                val (chats, _) = api.getUserDetails()
                                chats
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
                            } catch (e: Exception) {
                                Log.w("SearchViewModel", "Chat search failed", e)
                                emptyList()
                            }
                        }

                    val mailDeferred =
                        async {
                            try {
                                mailApi
                                    .getMail(50)
                                    .filter {
                                        it.subject.lowercase().contains(q) || it.bodyPreview.lowercase().contains(q)
                                    }.map {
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

                    _results.value = chatsDeferred.await() + mailDeferred.await()
                    _isSearching.value = false
                    lastSearchQuery = query
                }
        }
    }
