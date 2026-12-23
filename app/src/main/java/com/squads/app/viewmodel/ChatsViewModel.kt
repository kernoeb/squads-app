package com.squads.app.viewmodel

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.squads.app.auth.AuthManager
import com.squads.app.data.AmsUploadedImage
import com.squads.app.data.ChatConversation
import com.squads.app.data.ChatMediaApi
import com.squads.app.data.ChatMessage
import com.squads.app.data.ChatMessageComposer
import com.squads.app.data.EmojiManager
import com.squads.app.data.HttpException
import com.squads.app.data.NOTES_CHAT_ID
import com.squads.app.data.NetworkMonitor
import com.squads.app.data.PresenceAvailability
import com.squads.app.data.QUICK_REACTIONS
import com.squads.app.data.ReadMarker
import com.squads.app.data.TeamsApiClient
import com.squads.app.data.TrouterClient
import com.squads.app.data.escapeForTeamsHtml
import com.squads.app.data.push.ChatNotifier
import com.squads.app.data.repository.ChatRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.random.Random

@HiltViewModel
class ChatsViewModel
    @Inject
    constructor(
        private val api: TeamsApiClient,
        private val chatRepository: ChatRepository,
        private val networkMonitor: NetworkMonitor,
        private val trouterClient: TrouterClient,
        private val authManager: AuthManager,
        private val emojiManager: EmojiManager,
        private val chatMediaApi: ChatMediaApi,
        private val chatNotifier: ChatNotifier,
    ) : ViewModel() {
        private val _chats = MutableStateFlow<List<ChatConversation>>(emptyList())

        companion object {
            private const val TAG = "ChatsViewModel"
            private val WHITESPACE_RUN = Regex("\\s+")

            // Teams sends no "stopped typing" event, so the indicator has to expire on its own.
            // Keep it above the repeat interval of Control/Typing, or the indicator flickers.
            private const val TYPING_TIMEOUT_MS = 8_000L

            private const val OPEN_CHAT_TIMEOUT_MS = 15_000L

            // A list that stays at the top would otherwise retry a failing page in a loop.
            private const val OLDER_RETRY_DELAY_MS = 10_000L
        }

        val chats: StateFlow<List<ChatConversation>> = _chats

        private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
        val messages: StateFlow<List<ChatMessage>> = _messages

        private val _selectedChat = MutableStateFlow<ChatConversation?>(null)
        val selectedChat: StateFlow<ChatConversation?> = _selectedChat

        private val _presenceMap = MutableStateFlow<Map<String, PresenceAvailability>>(emptyMap())
        val presenceMap: StateFlow<Map<String, PresenceAvailability>> = _presenceMap

        // Chat id → sender name, empty when Teams does not tell us who is typing.
        private val _typingSenders = MutableStateFlow<Map<String, String>>(emptyMap())
        val typingSenders: StateFlow<Map<String, String>> = _typingSenders

        // How far the other person has read the open one-to-one chat, 0 when unknown.
        private val _readUpTo = MutableStateFlow(0L)
        val readUpTo: StateFlow<Long> = _readUpTo

        private val _isLoading = MutableStateFlow(false)
        val isLoading: StateFlow<Boolean> = _isLoading

        private val chatRefreshes = LatestLoad(viewModelScope, _isLoading)

        private val _messagesLoading = MutableStateFlow(false)
        val messagesLoading: StateFlow<Boolean> = _messagesLoading

        private val _error = MutableStateFlow<String?>(null)
        val error: StateFlow<String?> = _error

        // A react, edit or delete the server refused, shown once as a toast.
        private val _actionError = MutableSharedFlow<String>(extraBufferCapacity = 1)
        val actionError: SharedFlow<String> = _actionError

        private val imageUploads = MutableStateFlow<Map<String, Job>>(emptyMap())
        private val _failedUploads = MutableStateFlow<Map<String, ImageDraft>>(emptyMap())
        val failedUploads = _failedUploads.asStateFlow()

        data class ImageDraft(
            val text: String,
            val images: List<Uri>,
            val replyTo: ChatMessage?,
        )

        internal fun takeFailedUpload(chatId: String): ImageDraft? {
            val draft = _failedUploads.value[chatId] ?: return null
            _failedUploads.value -= chatId
            return draft
        }

        val uploadingChatIds = imageUploads.map { it.keys }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

        // Message actions reach Teams in the order they were made: a quick add then take back must not arrive swapped.
        private val messageActionLock = Mutex()
        private val messageActionJobs = mutableSetOf<Job>()
        private val pendingActions = mutableMapOf<Pair<String, String>, PendingActions>()

        // True while the search in the open chat loads older pages to find a match.
        private val _searchingOlder = MutableStateFlow(false)
        val searchingOlder: StateFlow<Boolean> = _searchingOlder

        private val olderSearches = LatestLoad(viewModelScope, _searchingOlder)

        // True while scrolling up loads the page before the oldest shown message.
        private val scrollingOlder = MutableStateFlow(false)
        private val olderScrolls = LatestLoad(viewModelScope, scrollingOlder)

        // True while older pages load to find a message opened from the Search tab.
        private val findingMessage = MutableStateFlow(false)
        private val messageFinds = LatestLoad(viewModelScope, findingMessage)
        private var findMessageJob: Job? = null
        private var findTarget: Pair<String, MessageTarget>? = null

        private val _foundMessageId = MutableStateFlow<String?>(null)
        val foundMessageId: StateFlow<String?> = _foundMessageId

        /** True while a page of older messages loads, for the search or for scrolling. */
        val loadingOlder: StateFlow<Boolean> =
            combine(_searchingOlder, scrollingOlder, findingMessage) { searching, scrolling, finding ->
                searching || scrolling || finding
            }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

        // False once the server has said the open chat has no older page.
        private val _hasOlder = MutableStateFlow(true)
        val hasOlder: StateFlow<Boolean> = _hasOlder

        // Search and scrolling share one page link: one page at a time, so none is loaded twice.
        // Each chat gets its own lock: a cancelled load keeps it until its request returns.
        private var olderPageLock = Mutex()

        // True once paging starts from the server's newest page. A refresh then keeps the shown messages,
        // or one that lands while an older page loads would leave a gap under it.
        private var olderLoaded = false
        private var olderPageUrl: String? = null

        @Volatile
        private var myDisplayName: String? = null
        private var chatPollingJob: Job? = null
        private var openChatJob: Job? = null

        // The chat [openChatJob] waits for.
        private var openingChatId: String? = null
        private var messagePollingJob: Job? = null
        private var chatRefreshJob: Job? = null
        private var messageRefreshJob: Job? = null
        private var presenceJob: Job? = null
        private val typingJobs = mutableMapOf<String, Job>()
        private var lastResumeTime = 0L

        init {
            api.invalidateCache()
            viewModelScope.launch { emojiManager.init() }
            viewModelScope.launch { chatRepository.observeChats().collect { _chats.value = it } }
            refreshChats()
            startChatPolling()
            startPresencePolling()
            loadMyInfo()
            trouterClient.start()
            collectTrouterEvents()
            keepOpenChatRead()
            observeAuthState()
        }

        // selectChat marks a chat as read once. A message can also arrive while its page is open, or before it is shown again.
        private fun keepOpenChatRead() {
            viewModelScope.launch {
                combine(
                    _chats,
                    chatNotifier.activeChatId,
                    chatNotifier.isAppInForeground,
                    _messagesLoading,
                ) { chats, activeId, inForeground, loading ->
                    activeId.takeIf { inForeground && !loading && chats.any { it.id == activeId && it.isUnread } }
                }.distinctUntilChanged().filterNotNull().collect { chatId ->
                    try {
                        val fresh = chatRepository.refreshMessages(chatId)
                        if (chatNotifier.activeChatId.value != chatId || !chatNotifier.isAppInForeground.value) return@collect
                        _messages.value = mergeWithOptimistic(fresh)
                        chatRepository.markChatAsRead(chatId, fresh.lastOrNull()?.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Marking the open chat as read failed", e)
                    }
                }
            }
        }

        private fun observeAuthState() {
            viewModelScope.launch {
                authManager.isAuthenticated
                    .drop(1)
                    .collect { authenticated ->
                        if (authenticated) reinitialize() else teardown()
                    }
            }
            viewModelScope.launch {
                authManager.tenantSwitchStarted.collect {
                    teardown()
                }
            }
            viewModelScope.launch {
                authManager.tenantSwitchVersion
                    .drop(1)
                    .collect {
                        if (authManager.isAuthenticated.value) reinitialize()
                    }
            }
        }

        private fun reinitialize() {
            cancelAllJobs()
            _chats.value = emptyList()
            _messages.value = emptyList()
            _selectedChat.value = null
            _messagesLoading.value = false
            _error.value = null
            _presenceMap.value = emptyMap()
            _typingSenders.value = emptyMap()
            myDisplayName = null
            lastResumeTime = 0L
            api.invalidateCache()
            refreshChats()
            startChatPolling()
            startPresencePolling()
            loadMyInfo()
            trouterClient.start()
        }

        private fun teardown() {
            cancelAllJobs()
            trouterClient.stop()
            _chats.value = emptyList()
            _messages.value = emptyList()
            _selectedChat.value = null
            _messagesLoading.value = false
            _presenceMap.value = emptyMap()
            _typingSenders.value = emptyMap()
        }

        private fun cancelAllJobs() {
            // An action that fails after sign-out would write its message back into the wiped database.
            messageActionJobs.toList().forEach { it.cancel() }
            messageActionJobs.clear()
            pendingActions.clear()
            imageUploads.value.values.forEach { it.cancel() }
            imageUploads.value = emptyMap()
            _failedUploads.value = emptyMap()
            chatRefreshes.cancel()
            resetOlderMessages()
            openChatJob?.cancel()
            openingChatId = null
            findMessageJob?.cancel()
            chatPollingJob?.cancel()
            messagePollingJob?.cancel()
            chatRefreshJob?.cancel()
            messageRefreshJob?.cancel()
            presenceJob?.cancel()
            typingJobs.values.forEach { it.cancel() }
            typingJobs.clear()
        }

        private fun loadMyInfo() {
            viewModelScope.launch {
                try {
                    val me = api.getMe()
                    myDisplayName = me.displayName
                    if (authManager.userName.value != me.displayName) {
                        authManager.updateUserName(me.displayName)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load user info", e)
                }
            }
        }

        private fun refreshChats() {
            chatRefreshes.launch {
                _error.value = null
                try {
                    chatRepository.refreshChats()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _error.value = e.message
                }
            }
        }

        private fun collectTrouterEvents() {
            // The background service may connect before this screen exists, so follow the state, not the one-time event.
            viewModelScope.launch {
                trouterClient.isConnected.collect { connected -> if (connected) onTrouterConnected() }
            }
            viewModelScope.launch {
                trouterClient.events.collect { event ->
                    when (event) {
                        is TrouterClient.Event.NewMessage -> onTrouterMessage(event)
                        is TrouterClient.Event.PresenceChanged -> onPresenceChanged(event)
                        is TrouterClient.Event.ReadHorizonUpdate -> {
                            refreshChatsDebounced()
                            event.marker?.let { showReadMarkers(event.chatId, listOf(it)) }
                        }
                        is TrouterClient.Event.Connected -> {}
                        is TrouterClient.Event.Typing -> onTyping(event)
                        is TrouterClient.Event.Disconnected -> {}
                    }
                }
            }
        }

        // Whose reading counts. In Notes the member is you.
        private fun ChatConversation.readerId(): String? = memberId?.takeIf { isOneOnOne && id != NOTES_CHAT_ID }

        private fun showReadMarkers(
            chatId: String,
            markers: List<ReadMarker>,
        ) {
            val chat = _selectedChat.value ?: return
            if (chat.id != chatId) return
            val readerId = chat.readerId() ?: return
            val upTo = markers.firstOrNull { it.userId == readerId }?.upTo ?: return
            // Never backwards: a live event can be newer than the answer to a request.
            _readUpTo.value = maxOf(_readUpTo.value, upTo)
        }

        private fun loadReadMarkers() {
            val chat = _selectedChat.value ?: return
            if (chat.readerId() == null) return
            viewModelScope.launch {
                try {
                    showReadMarkers(chat.id, api.getReadMarkers(chat.id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Loading read markers failed", e)
                }
            }
        }

        private fun onTrouterConnected() {
            // Markers that moved while the socket was down sent no event.
            loadReadMarkers()
            viewModelScope.launch {
                _chats.first { it.isNotEmpty() }
                val memberIds = oneOnOneMemberIds()
                if (memberIds.isNotEmpty()) {
                    trouterClient.subscribePresence(memberIds)
                }
            }
        }

        private fun oneOnOneMemberIds(): List<String> =
            _chats.value
                .filter { it.isOneOnOne && it.memberId != null }
                .mapNotNull { it.memberId }
                .distinct()

        private fun onPresenceChanged(event: TrouterClient.Event.PresenceChanged) {
            val current = _presenceMap.value.toMutableMap()
            current[event.userId] = PresenceAvailability.fromString(event.availability)
            _presenceMap.value = current
        }

        private fun onTyping(event: TrouterClient.Event.Typing) {
            _typingSenders.value = _typingSenders.value + (event.chatId to event.senderName)
            typingJobs.remove(event.chatId)?.cancel()
            typingJobs[event.chatId] =
                viewModelScope.launch {
                    delay(TYPING_TIMEOUT_MS)
                    _typingSenders.value = _typingSenders.value - event.chatId
                    typingJobs.remove(event.chatId)
                }
        }

        private fun refreshChatsDebounced() {
            chatRefreshJob?.cancel()
            chatRefreshJob =
                viewModelScope.launch {
                    delay(300)
                    api.invalidateCache()
                    try {
                        chatRepository.refreshChats()
                    } catch (e: Exception) {
                        Log.w(TAG, "Debounced chat refresh failed", e)
                    }
                }
        }

        private fun onTrouterMessage(event: TrouterClient.Event.NewMessage) {
            refreshChatsDebounced()
            // Debounce message refresh for the selected chat
            if (event.chatId == _selectedChat.value?.id) {
                val chatId = event.chatId
                messageRefreshJob?.cancel()
                messageRefreshJob =
                    viewModelScope.launch {
                        delay(300)
                        if (chatId != _selectedChat.value?.id) return@launch
                        try {
                            val fresh = chatRepository.refreshMessages(chatId)
                            if (chatId != _selectedChat.value?.id) return@launch
                            _messages.value = mergeWithOptimistic(fresh)
                        } catch (e: Exception) {
                            Log.w(TAG, "Trouter message refresh failed", e)
                        }
                    }
            }
        }

        // The push service keeps the process alive, so polls would run all day. An overdue one runs as soon as the app is back.
        private suspend fun awaitForeground() {
            chatNotifier.isAppInForeground.first { it }
        }

        private fun startChatPolling() {
            chatPollingJob?.cancel()
            chatPollingJob =
                viewModelScope.launch {
                    while (isActive) {
                        delay(if (trouterClient.isConnected.value) 60_000 else 15_000)
                        awaitForeground()
                        if (!networkMonitor.isOnline.value) continue
                        try {
                            chatRepository.refreshChats()
                        } catch (e: Exception) {
                            Log.w(TAG, "Chat polling refresh failed", e)
                        }
                    }
                }
        }

        /** Opens a chat known only by its id, for example from a search result. Waits for the chat list if needed. */
        fun openChat(chatId: String) {
            if (_selectedChat.value?.id == chatId) return
            _chats.value.firstOrNull { it.id == chatId }?.let {
                selectChat(it)
                return
            }
            // Do not leave the previous chat on screen, or a message typed now would go to it.
            openChatJob?.cancel()
            resetOlderMessages()
            stopMessagePolling()
            _selectedChat.value = null
            _messages.value = emptyList()
            _messagesLoading.value = true
            openingChatId = chatId
            openChatJob =
                viewModelScope.launch {
                    val chat =
                        withTimeoutOrNull(OPEN_CHAT_TIMEOUT_MS) {
                            _chats.first { list -> list.any { it.id == chatId } }.first { it.id == chatId }
                        }
                    if (chat == null) {
                        _messagesLoading.value = false
                        _error.value = "Chat not found"
                    } else {
                        selectChat(chat)
                    }
                }
        }

        fun selectChat(chat: ChatConversation) {
            openChatJob?.cancel()
            openingChatId = null
            resetOlderMessages()
            _selectedChat.value = chat
            _readUpTo.value = 0L
            loadReadMarkers()
            chatNotifier.activeChatId.value = chat.id
            chatNotifier.cancelForChat(chat.id)
            _messages.value = emptyList()
            _messagesLoading.value = true
            viewModelScope.launch {
                try {
                    // Show what we saved last time at once, then replace it with the server's answer.
                    // Local copies are left out: Room keeps them without their client id, so no echo would replace them.
                    val cached =
                        try {
                            chatRepository.cachedMessages(chat.id).filterNot { it.id.startsWith(LOCAL_ID_PREFIX) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to read cached messages", e)
                            emptyList()
                        }
                    if (_selectedChat.value?.id != chat.id) return@launch
                    if (cached.isNotEmpty() && _messages.value.isEmpty()) _messages.value = cached
                    val page = chatRepository.refreshMessagesPage(chat.id)
                    // The user may have opened another chat while this one was loading.
                    if (_selectedChat.value?.id != chat.id) return@launch
                    _messages.value = mergeWithOptimistic(page.messages)
                    // A search may have started paging already.
                    if (!olderLoaded) startPaging(page.olderPageUrl)
                    if (chat.isUnread) {
                        chatRepository.markChatAsRead(chat.id, page.messages.lastOrNull()?.id)
                    }
                } catch (e: Exception) {
                    if (_selectedChat.value?.id == chat.id) _error.value = "Failed to load messages: ${e.message}"
                } finally {
                    if (_selectedChat.value?.id == chat.id) _messagesLoading.value = false
                }
            }
            startMessagePolling(chat.id)
        }

        private fun mergeWithOptimistic(server: List<ChatMessage>): List<ChatMessage> {
            val merged = mergeWithOptimistic(_messages.value, server)
            return if (olderLoaded) withOlder(_messages.value, merged) else merged
        }

        // Also cancels loads for the previous chat.
        private fun resetOlderMessages() {
            olderSearches.cancel()
            olderScrolls.cancel()
            messageFinds.cancel()
            olderPageLock = Mutex()
            olderLoaded = false
            olderPageUrl = null
            _hasOlder.value = true
        }

        // [link] leads to the page before the newest one.
        private fun startPaging(link: String?) {
            olderLoaded = true
            olderPageUrl = link
            if (link == null) _hasOlder.value = false
        }

        /** Loads the page before the oldest shown message, unless a page is loading or there is none. */
        fun loadOlderMessages() {
            val chatId = _selectedChat.value?.id ?: return
            // While the first page loads, its link is not known yet and would be fetched twice.
            if (!_hasOlder.value || _searchingOlder.value || scrollingOlder.value || _messagesLoading.value) return
            olderScrolls.launch {
                try {
                    // A page of hidden events adds no row, so the list would not move to ask for the next one.
                    do {
                        val shown = _messages.value.size
                    } while (loadOlderPage(chatId) && _messages.value.size == shown)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Loading older messages failed", e)
                    // Still loading while it waits: when it ends, a list still at the top asks again.
                    delay(OLDER_RETRY_DELAY_MS)
                }
            }
        }

        /**
         * Loads older pages of the open chat until it holds [wantedMatches] messages that contain [query],
         * there is no older page, or [CHAT_SEARCH_MESSAGE_CAP] messages are shown.
         */
        fun searchOlderMessages(
            query: String,
            wantedMatches: Int = 1,
        ) {
            val chatId = _selectedChat.value?.id
            if (chatId == null || query.isBlank()) {
                olderSearches.cancel()
                return
            }
            olderSearches.launch {
                try {
                    val wanted = { findMatches(_messages.value, query).size < wantedMatches && canLoadOlder() }
                    while (loadOlderPage(chatId, wanted)) {
                        // Each turn loads one page.
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Loading older messages failed", e)
                }
            }
        }

        /**
         * Loads older pages of [chatId] until [target] is shown, there is no older page,
         * or [CHAT_SEARCH_MESSAGE_CAP] messages are shown. Call it after [openChat].
         * The id of the message, once found, goes to [foundMessageId].
         */
        fun findMessage(
            chatId: String,
            target: MessageTarget,
        ) {
            findMessageJob?.cancel()
            findTarget = chatId to target
            _foundMessageId.value = null
            // Waits outside messageFinds: opening the chat cancels older loads, and would cancel the wait too.
            findMessageJob =
                viewModelScope.launch {
                    val ready =
                        withTimeoutOrNull(OPEN_CHAT_TIMEOUT_MS) {
                            combine(_selectedChat, _messagesLoading) { chat, loading -> chat?.id == chatId && !loading }
                                .first { it }
                        }
                    if (ready == null) return@launch
                    val found = { findTargetMessage(_messages.value, target) }
                    if (targetWindowShown(_messages.value, target)) {
                        _foundMessageId.value = found()
                        return@launch
                    }
                    messageFinds.launch {
                        try {
                            while (loadOlderPage(chatId) { !targetWindowShown(_messages.value, target) && canLoadOlder() }) {
                                // Each turn loads one page.
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Loading older messages failed", e)
                        }
                        if (_selectedChat.value?.id == chatId) _foundMessageId.value = found()
                    }
                }
        }

        /** Stops [findMessage] for this message only, so a page that closes late cannot stop the next one. */
        fun stopFindingMessage(
            chatId: String,
            target: MessageTarget,
        ) {
            if (findTarget != chatId to target) return
            findTarget = null
            findMessageJob?.cancel()
            messageFinds.cancel()
            _foundMessageId.value = null
        }

        /** True when the open chat may have older messages that the search has not loaded yet. */
        fun canLoadOlder(): Boolean = _hasOlder.value && _messages.value.size < CHAT_SEARCH_MESSAGE_CAP

        // Loads one page if [wanted] still holds once the lock is taken. Returns false when nothing more can be loaded.
        private suspend fun loadOlderPage(
            chatId: String,
            wanted: () -> Boolean = { true },
        ): Boolean =
            olderPageLock.withLock {
                // Another load may have reached the end, or the chat changed, while this one waited.
                if (_selectedChat.value?.id != chatId || !_hasOlder.value || !wanted()) return@withLock false
                if (!olderLoaded) {
                    // The shown messages may come from an old cache: show the newest page again, so the older one joins it.
                    val newest = chatRepository.refreshMessagesPage(chatId)
                    if (_selectedChat.value?.id != chatId) return@withLock false
                    _messages.value = mergeWithOptimistic(newest.messages)
                    startPaging(newest.olderPageUrl)
                }
                val link = olderPageUrl ?: return@withLock false
                val page = api.getOlderChatMessages(chatId, link)
                if (_selectedChat.value?.id != chatId) return@withLock false
                olderPageUrl = page.olderPageUrl
                // The same link again would load the same page forever.
                if (page.olderPageUrl == null || page.olderPageUrl == link) _hasOlder.value = false
                _messages.value = withOlderPage(_messages.value, page.messages)
                _hasOlder.value
            }

        private fun startMessagePolling(chatId: String) {
            messagePollingJob?.cancel()
            messagePollingJob =
                viewModelScope.launch {
                    while (isActive) {
                        delay(if (trouterClient.isConnected.value) 30_000 else 10_000)
                        awaitForeground()
                        if (!networkMonitor.isOnline.value) continue
                        if (!trouterClient.isConnected.value) loadReadMarkers()
                        try {
                            val fresh = chatRepository.refreshMessages(chatId)
                            val merged = mergeWithOptimistic(fresh)
                            if (merged.map { it.id } != _messages.value.map { it.id }) {
                                _messages.value = merged
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "Message polling refresh failed", e)
                        }
                    }
                }
        }

        private fun startPresencePolling() {
            presenceJob?.cancel()
            presenceJob =
                viewModelScope.launch {
                    _chats.first { it.isNotEmpty() }
                    // Skip initial fetch if Trouter is already connected (it will subscribe)
                    if (!trouterClient.isConnected.value) {
                        fetchPresences()
                    }
                    while (isActive) {
                        delay(300_000)
                        awaitForeground()
                        if (!networkMonitor.isOnline.value) continue
                        fetchPresences()
                    }
                }
        }

        private suspend fun fetchPresences() {
            val memberIds = oneOnOneMemberIds()
            if (memberIds.isNotEmpty()) {
                try {
                    _presenceMap.value = api.getPresences(memberIds)
                } catch (e: Exception) {
                    Log.w(TAG, "Presence fetch failed", e)
                }
            }
        }

        fun onAppResumed() {
            val now = System.currentTimeMillis()
            if (now - lastResumeTime < 5_000) return
            lastResumeTime = now
            chatRefreshJob?.cancel()
            chatRefreshJob =
                viewModelScope.launch {
                    try {
                        chatRepository.refreshChats()
                    } catch (e: Exception) {
                        Log.w(TAG, "Resume refresh failed", e)
                    }
                }
            val chatId = _selectedChat.value?.id ?: return
            loadReadMarkers()
            messageRefreshJob?.cancel()
            messageRefreshJob =
                viewModelScope.launch {
                    try {
                        val fresh = chatRepository.refreshMessages(chatId)
                        if (chatId != _selectedChat.value?.id) return@launch
                        _messages.value = mergeWithOptimistic(fresh)
                    } catch (e: Exception) {
                        Log.w(TAG, "Resume message refresh failed", e)
                    }
                }
        }

        fun stopMessagePolling() {
            stopOpeningChat()
            messagePollingJob?.cancel()
            messagePollingJob = null
            chatNotifier.activeChatId.value = null
        }

        /** Stops polling only if [chatId] is still the open chat, so a page that closes late cannot stop the next one. */
        fun stopMessagePolling(chatId: String) {
            if (openingChatId == chatId) stopOpeningChat()
            if (chatNotifier.activeChatId.value == chatId) chatNotifier.activeChatId.value = null
            if (_selectedChat.value?.id == chatId) stopMessagePolling()
        }

        // A chat found after its page closed would count as open: its messages marked as read, its notifications hidden.
        private fun stopOpeningChat() {
            if (openingChatId == null) return
            openingChatId = null
            openChatJob?.cancel()
        }

        /** Restarts polling for the open chat when its page comes back, for example after a screen rotation. */
        fun resumeMessagePolling(chatId: String) {
            if (_selectedChat.value?.id == chatId) {
                chatNotifier.activeChatId.value = chatId
                chatNotifier.cancelForChat(chatId)
                if (messagePollingJob?.isActive != true) startMessagePolling(chatId)
            }
        }

        fun sendMessage(
            chatId: String,
            content: String,
            replyTo: ChatMessage? = null,
        ) {
            if (content.isBlank() || chatId.isBlank()) return

            val senderObjectId = api.myUserId.value ?: ""
            val senderDisplayName = myDisplayName ?: "You"

            val escapedContent = content.escapeForTeamsHtml()

            val htmlContent =
                if (replyTo != null) {
                    val replyName =
                        (if (replyTo.isFromMe) senderDisplayName else replyTo.senderName)
                            .replace(WHITESPACE_RUN, " ")
                            .trim()
                            .escapeForTeamsHtml()
                    val preview = replyTo.content.take(200).escapeForTeamsHtml()
                    "<blockquote itemtype=\"http://schema.skype.com/Reply\">" +
                        "<strong>$replyName</strong>" +
                        "<div itemprop=\"preview\">$preview</div>" +
                        "</blockquote>" +
                        "<p>$escapedContent</p>"
                } else {
                    escapedContent
                }

            val clientMessageId = Random.nextLong(1, Long.MAX_VALUE).toString()
            val newMsg =
                ChatMessage(
                    id = "$LOCAL_ID_PREFIX$clientMessageId",
                    clientMessageId = clientMessageId,
                    content = content,
                    contentHtml = htmlContent,
                    senderName = senderDisplayName,
                    senderId = "me",
                    senderObjectId = senderObjectId,
                    timestamp = java.time.LocalDateTime.now(),
                    isFromMe = true,
                    replyToName =
                        replyTo?.let {
                            if (it.isFromMe) senderDisplayName else it.senderName
                        },
                    replyToPreview = replyTo?.content?.take(200),
                )
            _messages.value = _messages.value + newMsg

            viewModelScope.launch {
                try {
                    chatRepository.insertLocalMessage(chatId, newMsg)
                    if (replyTo != null) {
                        api.sendHtmlMessage(chatId, htmlContent, clientMessageId)
                    } else {
                        api.sendTextMessage(chatId, content, clientMessageId)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Send failed, removing optimistic message ${newMsg.id}", e)
                    _messages.value = _messages.value.filterNot { it.id == newMsg.id }
                    _error.value = "Failed to send: ${e.message}"
                }
            }
        }

        fun sendMessageWithImages(
            context: Context,
            chatId: String,
            content: String,
            imageUris: List<Uri>,
            replyTo: ChatMessage? = null,
            onQueued: () -> Unit,
        ) {
            if (chatId != _selectedChat.value?.id || imageUris.isEmpty() || chatId in imageUploads.value) return

            val appContext = context.applicationContext
            val senderObjectId = api.myUserId.value ?: ""
            val senderDisplayName = myDisplayName ?: "You"

            viewModelScope.launch {
                val job = checkNotNull(coroutineContext[Job])
                imageUploads.value += chatId to job
                job.invokeOnCompletion {
                    if (imageUploads.value[chatId] === job) imageUploads.value -= chatId
                }
                onQueued()
                val uploaded = mutableListOf<AmsUploadedImage>()
                try {
                    for (uri in imageUris) {
                        val name = withContext(Dispatchers.IO) { queryDisplayName(appContext, uri) ?: "image.jpg" }
                        uploaded += chatMediaApi.uploadImage(chatId, name, appContext, uri)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isActive) return@launch
                    Log.w(TAG, "Image upload failed: ${e.javaClass.simpleName}")
                    _failedUploads.value += chatId to ImageDraft(content, imageUris, replyTo)
                    _actionError.tryEmit("Could not upload image.")
                    return@launch
                }

                val composed =
                    ChatMessageComposer.compose(
                        text = content,
                        replyTo = replyTo,
                        senderDisplayName = senderDisplayName,
                        images = uploaded,
                    )
                val clientMessageId = Random.nextLong(1, Long.MAX_VALUE).toString()
                val newMsg =
                    ChatMessage(
                        id = "$LOCAL_ID_PREFIX$clientMessageId",
                        clientMessageId = clientMessageId,
                        content = composed.plainText,
                        contentHtml = composed.html,
                        senderName = senderDisplayName,
                        senderId = "me",
                        senderObjectId = senderObjectId,
                        timestamp = java.time.LocalDateTime.now(),
                        isFromMe = true,
                        imageUrls = composed.imageUrls,
                        replyToName =
                            replyTo?.let {
                                if (it.isFromMe) senderDisplayName else it.senderName
                            },
                        replyToPreview = replyTo?.content?.take(200),
                    )
                if (_selectedChat.value?.id == chatId) _messages.value = _messages.value + newMsg

                try {
                    chatRepository.insertLocalMessage(chatId, newMsg)
                    api.sendHtmlMessage(chatId, composed.html, clientMessageId, composed.amsReferences)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isActive) return@launch
                    Log.w(TAG, "Send image message failed, removing optimistic ${newMsg.id}", e)
                    _messages.value = _messages.value.filterNot { it.id == newMsg.id }
                    _failedUploads.value += chatId to ImageDraft(content, imageUris, replyTo)
                    _actionError.tryEmit("Could not send message.")
                    runCatching { chatRepository.deleteLocalMessage(chatId, newMsg.id) }
                        .onFailure { Log.w(TAG, "Could not remove failed image message", it) }
                }
            }
        }

        private fun queryDisplayName(
            context: Context,
            uri: Uri,
        ): String? =
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }.getOrNull()

        fun toggleReaction(
            chatId: String,
            message: ChatMessage,
            key: String,
        ) {
            if (chatId.isBlank() || key.isBlank() || message.id.startsWith(LOCAL_ID_PREFIX)) return
            val current = _messages.value.firstOrNull { it.id == message.id } ?: return
            val remove = current.hasMyReaction(key)
            val emoji =
                current.reactions.firstOrNull { it.key == key }?.emoji
                    ?: QUICK_REACTIONS.firstOrNull { it.first == key }?.second
                    ?: return
            val change = { msg: ChatMessage -> if (msg.hasMyReaction(key) == remove) msg.withReactionToggled(key, emoji) else msg }
            applyMessageAction(chatId, current, change, "Could not save the reaction.") {
                api.setReaction(chatId, message.id, key, remove)
            }
        }

        fun editMessage(
            chatId: String,
            message: ChatMessage,
            newText: String,
        ) {
            val text = newText.trim()
            // The message shown now: reactions may have changed since the edit started.
            val current = _messages.value.firstOrNull { it.id == message.id } ?: return
            if (chatId.isBlank() || text.isBlank() || !current.canEdit() || text == current.content) return
            val html = editedHtml(current, text)
            val change = { msg: ChatMessage -> msg.copy(content = text, contentHtml = html, isEdited = true) }
            applyMessageAction(chatId, current, change, "Could not edit the message.") {
                api.editMessage(chatId, current.id, html, hasFiles = current.hasAttachedFiles())
            }
        }

        fun deleteMessage(
            chatId: String,
            message: ChatMessage,
        ) {
            val current = _messages.value.firstOrNull { it.id == message.id } ?: return
            if (chatId.isBlank() || !current.canDelete()) return
            applyMessageAction(chatId, current, { null }, "Could not delete the message.") {
                api.deleteMessage(chatId, current.id)
            }
        }

        // Shows [change] at once (null removes the message), then tells Teams. If Teams refuses, only this
        // message goes back, once its last action is answered, so messages that arrived meanwhile stay.
        private fun applyMessageAction(
            chatId: String,
            current: ChatMessage,
            change: (ChatMessage) -> ChatMessage?,
            failure: String,
            call: suspend () -> Unit,
        ) {
            val key = chatId to current.id
            val pending = pendingActions.getOrPut(key) { PendingActions(current) }
            val updated = pending.start(current, change)
            replaceShown(current.id, updated)
            viewModelScope.launch {
                val job = checkNotNull(coroutineContext[Job])
                messageActionJobs += job
                try {
                    val accepted =
                        try {
                            messageActionLock.withLock {
                                if (updated != null) {
                                    chatRepository.insertLocalMessage(chatId, updated)
                                } else {
                                    chatRepository.deleteLocalMessage(chatId, current.id)
                                }
                                call()
                            }
                            true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Message action failed: ${(e as? HttpException)?.summary ?: e.javaClass.simpleName}")
                            _actionError.tryEmit(failure)
                            false
                        }
                    if (!pending.finish(change, accepted)) return@launch
                    pendingActions.remove(key)
                    val restored = pending.toRestore ?: return@launch
                    if (_selectedChat.value?.id == chatId) undoShown(restored, pending.shown)
                    runCatching { chatRepository.insertLocalMessage(chatId, restored) }
                } finally {
                    messageActionJobs -= job
                }
            }
        }

        private fun replaceShown(
            id: String,
            updated: ChatMessage?,
        ) {
            _messages.value =
                if (updated == null) {
                    _messages.value.filterNot { it.id == id }
                } else {
                    _messages.value.map { if (it.id == id) updated else it }
                }
        }

        // Puts [before] back unless a refresh has already replaced the change.
        private fun undoShown(
            before: ChatMessage,
            updated: ChatMessage?,
        ) {
            val shown = _messages.value
            if (updated == null) {
                if (shown.any { it.id == before.id }) return
                _messages.value = (shown + before).sortedBy { it.timestamp }
            } else if (shown.any { it == updated }) {
                _messages.value = shown.map { if (it.id == before.id) before else it }
            }
        }
    }
