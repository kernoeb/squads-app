package com.squads.app.viewmodel

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.squads.app.auth.AuthManager
import com.squads.app.data.MailApi
import com.squads.app.data.MailAttachment
import com.squads.app.data.MailFolder
import com.squads.app.data.MailMessage
import com.squads.app.data.repository.MailRepository
import com.squads.app.ui.mail.MailAttachmentHelper
import com.squads.app.ui.mail.keepMissingBranches
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MailViewModel
    @Inject
    constructor(
        private val mailApi: MailApi,
        private val mailRepository: MailRepository,
        private val authManager: AuthManager,
        val okHttpClient: OkHttpClient,
    ) : ViewModel() {
        private val _folders = MutableStateFlow<List<MailFolder>>(emptyList())
        val folders: StateFlow<List<MailFolder>> = _folders

        private val _currentFolderId = MutableStateFlow<String?>(null)
        val currentFolderId: StateFlow<String?> = _currentFolderId

        val messages: StateFlow<List<MailMessage>> =
            _currentFolderId
                .flatMapLatest { folderId ->
                    if (folderId != null) {
                        mailRepository.observeMailByFolder(folderId)
                    } else {
                        flowOf(emptyList())
                    }
                }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

        private val _selectedMail = MutableStateFlow<MailMessage?>(null)
        val selectedMail: StateFlow<MailMessage?> = _selectedMail

        private val _isLoading = MutableStateFlow(false)
        val isLoading: StateFlow<Boolean> = _isLoading

        private val _foldersLoading = MutableStateFlow(true)
        val foldersLoading: StateFlow<Boolean> = _foldersLoading

        private val _isDetailLoading = MutableStateFlow(false)
        val isDetailLoading: StateFlow<Boolean> = _isDetailLoading

        private val _authToken = MutableStateFlow<String?>(null)
        val authToken: StateFlow<String?> = _authToken

        private val _openMailFailed = MutableStateFlow(false)
        val openMailFailed: StateFlow<Boolean> = _openMailFailed

        private val _error = MutableStateFlow<String?>(null)
        val error: StateFlow<String?> = _error

        private val _hasMore = MutableStateFlow(false)
        val hasMore: StateFlow<Boolean> = _hasMore

        private val _isLoadingMore = MutableStateFlow(false)
        val isLoadingMore: StateFlow<Boolean> = _isLoadingMore

        private val _downloadingAttachmentId = MutableStateFlow<String?>(null)
        val downloadingAttachmentId: StateFlow<String?> = _downloadingAttachmentId

        private val _statusMessage = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val statusMessage: SharedFlow<String> = _statusMessage

        private var nextPageLink: String? = null
        private var lastLoadTime = 0L
        private var openingMailId: String? = null
        private val refreshes = LatestLoad(viewModelScope, _isLoading)
        private val pages = LatestLoad(viewModelScope, _isLoadingMore)
        private val movingIds = mutableSetOf<String>()
        private val _readUpdates = MutableStateFlow<Set<String>>(emptySet())
        val readUpdates: StateFlow<Set<String>> = _readUpdates
        private var deletedItemsId: String? = null
        private val folderLoads = LatestLoad(viewModelScope, _foldersLoading)
        private var quietFolderRefreshJob: Job? = null
        private var folderRefreshPending = false

        init {
            loadFolders()
            viewModelScope.launch {
                authManager.onSessionStart().collect {
                    deletedItemsId = null
                    pages.cancel()
                    refreshes.cancel()
                    quietFolderRefreshJob?.cancel()
                    quietFolderRefreshJob = null
                    folderRefreshPending = false
                    nextPageLink = null
                    _hasMore.value = false
                    lastLoadTime = 0L
                    _selectedMail.value = null
                    _currentFolderId.value = null
                    _folders.value = emptyList()
                    loadFolders()
                }
            }
        }

        private fun loadFolders() {
            folderLoads.launch {
                try {
                    // Open the inbox first: a large folder tree takes many requests, and the mail must not wait for it.
                    val inboxId =
                        try {
                            mailApi.wellKnownFolderId("inbox")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    if (inboxId != null) openFirstFolder(inboxId)
                    val folders = mailRepository.getMailFolders()
                    _folders.value = keepMissingBranches(folders, _folders.value)
                    folders.firstOrNull()?.let { openFirstFolder(it.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to load folders", e)
                }
            }
        }

        private fun openFirstFolder(folderId: String) {
            if (_currentFolderId.value != null) return
            _currentFolderId.value = folderId
            refreshMail(forceRefresh = true, refreshFolders = false)
        }

        private fun refreshFoldersQuietly() {
            // A running refresh may have read the old counts already, so it runs once more when it ends.
            folderRefreshPending = true
            if (quietFolderRefreshJob?.isActive == true) return
            quietFolderRefreshJob =
                viewModelScope.launch {
                    _foldersLoading.first { !it }
                    while (folderRefreshPending) {
                        folderRefreshPending = false
                        try {
                            _folders.value = keepMissingBranches(mailRepository.getMailFolders(), _folders.value)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w("MailViewModel", "Failed to refresh folders", e)
                        }
                    }
                }
        }

        /** Updates the count here, because loading the whole folder tree for each mail read costs too many requests. */
        private fun updateUnreadCount(
            folderId: String,
            isRead: Boolean,
        ) {
            val change = if (isRead) -1 else 1
            _folders.value =
                _folders.value.map { folder ->
                    if (folder.id == folderId) {
                        folder.copy(unreadItemCount = (folder.unreadItemCount + change).coerceAtLeast(0))
                    } else {
                        folder
                    }
                }
            // A load in progress can still bring back the old count.
            if (_foldersLoading.value || quietFolderRefreshJob?.isActive == true) refreshFoldersQuietly()
        }

        fun onAppResumed() {
            // With no folder yet there is nothing to refresh: retry the folders, which refresh the mail.
            if (_currentFolderId.value == null) {
                if (!_foldersLoading.value) loadFolders()
                return
            }
            val now = System.currentTimeMillis()
            if (now - lastLoadTime < 5_000) return
            refreshMail(forceRefresh = true)
        }

        fun switchFolder(folderId: String) {
            if (_currentFolderId.value == folderId) return
            _currentFolderId.value = folderId
            nextPageLink = null
            _hasMore.value = false
            lastLoadTime = 0L
            refreshMail(forceRefresh = true, refreshFolders = false)
        }

        fun refreshMail(
            forceRefresh: Boolean = false,
            refreshFolders: Boolean = true,
        ) {
            val now = System.currentTimeMillis()
            if (!forceRefresh && now - lastLoadTime < 60_000 && lastLoadTime > 0) return

            pages.cancel()
            refreshes.launch {
                _error.value = null
                try {
                    val next = mailRepository.loadPage(folderId = _currentFolderId.value)
                    ensureActive()
                    nextPageLink = next
                    _hasMore.value = nextPageLink != null
                    lastLoadTime = System.currentTimeMillis()
                    if (refreshFolders) refreshFoldersQuietly()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _error.value = e.message
                }
            }
        }

        fun loadMoreMail() {
            val link = nextPageLink ?: return
            if (_isLoadingMore.value || _isLoading.value) return
            val folderId = _currentFolderId.value
            pages.launch {
                try {
                    val next = mailRepository.loadPage(folderId = folderId, nextLink = link)
                    ensureActive()
                    if (_currentFolderId.value == folderId) {
                        nextPageLink = next
                        _hasMore.value = next != null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to load more mail", e)
                    _hasMore.value = false
                    _statusMessage.tryEmit("Could not load older mail. Refresh to retry.")
                }
            }
        }

        fun selectMail(mail: MailMessage) {
            openingMailId = null
            _selectedMail.value = mail
            _isDetailLoading.value = true
            viewModelScope.launch {
                try {
                    coroutineScope {
                        val detailDeferred = async { mailApi.getMailDetail(mail.id) }
                        val tokenDeferred =
                            async {
                                try {
                                    mailApi.getGraphToken()
                                } catch (_: Exception) {
                                    null
                                }
                            }
                        val detail = detailDeferred.await()
                        val token = tokenDeferred.await()
                        if (_selectedMail.value?.id != mail.id) return@coroutineScope
                        _selectedMail.value = detail
                        _authToken.value = token
                        if (!detail.isRead) updateRead(detail, isRead = true, notify = false)
                    }
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to load mail detail", e)
                } finally {
                    if (_selectedMail.value?.id == mail.id) _isDetailLoading.value = false
                }
            }
        }

        /** Opens a mail known only by its id, for example from a search result. */
        fun openMail(mailId: String) {
            if (_selectedMail.value?.id == mailId || openingMailId == mailId) return
            openingMailId = mailId
            _openMailFailed.value = false
            _selectedMail.value = null
            _isDetailLoading.value = true
            viewModelScope.launch {
                try {
                    coroutineScope {
                        val detailDeferred = async { mailApi.getMailDetail(mailId) }
                        val tokenDeferred =
                            async {
                                try {
                                    mailApi.getGraphToken()
                                } catch (_: Exception) {
                                    null
                                }
                            }
                        val detail = detailDeferred.await()
                        val token = tokenDeferred.await()
                        if (openingMailId != mailId) return@coroutineScope
                        _selectedMail.value = detail
                        _authToken.value = token
                        if (!detail.isRead) updateRead(detail, isRead = true, notify = false)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to open mail", e)
                    if (openingMailId == mailId) _openMailFailed.value = true
                } finally {
                    if (openingMailId == mailId) {
                        openingMailId = null
                        _isDetailLoading.value = false
                    }
                }
            }
        }

        fun clearSelection() {
            openingMailId = null
            _isDetailLoading.value = false
            _openMailFailed.value = false
            _selectedMail.value = null
            _authToken.value = null
        }

        fun toggleRead(mail: MailMessage) {
            val current = _selectedMail.value ?: return
            if (current.id != mail.id || _isDetailLoading.value || mail.id in _readUpdates.value) return
            updateRead(current, isRead = !current.isRead, notify = true)
        }

        private fun updateRead(
            mail: MailMessage,
            isRead: Boolean,
            notify: Boolean,
        ) {
            if (mail.id in _readUpdates.value) return
            _readUpdates.value += mail.id
            _selectedMail.value = mail.copy(isRead = isRead)
            viewModelScope.launch {
                try {
                    mailRepository.setRead(mail.id, isRead)
                    updateUnreadCount(mail.folderId, isRead)
                    if (notify) _statusMessage.tryEmit(if (isRead) "Marked as read" else "Marked as unread")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Read update failed: ${e.javaClass.simpleName}")
                    if (_selectedMail.value?.id == mail.id) {
                        _selectedMail.value = _selectedMail.value?.copy(isRead = !isRead)
                    }
                    if (notify) _statusMessage.tryEmit("Could not update read status.")
                } finally {
                    _readUpdates.value -= mail.id
                }
            }
        }

        suspend fun needsDeleteConfirmation(mail: MailMessage): Boolean? =
            try {
                mail.folderId == deletedItemsFolderId()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _statusMessage.tryEmit("Could not check the Deleted Items folder.")
                null
            }

        fun moveMail(
            mail: MailMessage,
            archive: Boolean,
            permanentDeleteConfirmed: Boolean = false,
            goBack: () -> Unit,
        ) {
            if (!archive && (deletedItemsId == null || (mail.folderId == deletedItemsId) != permanentDeleteConfirmed)) return
            if (_selectedMail.value?.id != mail.id || !movingIds.add(mail.id)) return
            goBack()
            viewModelScope.launch {
                try {
                    if (archive) {
                        mailRepository.moveMail(mail.id, "archive")
                        _statusMessage.tryEmit("Archived")
                    } else if (permanentDeleteConfirmed) {
                        mailRepository.deleteMail(mail.id)
                        _statusMessage.tryEmit("Deleted permanently")
                    } else {
                        mailRepository.moveMail(mail.id, "deleteditems")
                        _statusMessage.tryEmit("Moved to Deleted Items")
                    }
                    // Graph's nextLink uses $skip. Removing a row shifts every later page.
                    nextPageLink = null
                    _hasMore.value = false
                    refreshMail(forceRefresh = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Mail action failed: ${e.javaClass.simpleName}")
                    refreshMail(forceRefresh = true)
                    _statusMessage.tryEmit(if (archive) "Could not archive email." else "Could not delete email.")
                } finally {
                    movingIds.remove(mail.id)
                }
            }
        }

        private suspend fun deletedItemsFolderId(): String =
            deletedItemsId ?: mailApi.wellKnownFolderId("deleteditems").also { deletedItemsId = it }

        fun downloadAndOpenAttachment(
            context: Context,
            mailId: String,
            attachment: MailAttachment,
        ) {
            if (_downloadingAttachmentId.value != null) return
            val appContext = context.applicationContext
            val generation = MailAttachmentHelper.generation
            viewModelScope.launch {
                _downloadingAttachmentId.value = attachment.id
                try {
                    val file =
                        withContext(Dispatchers.IO) {
                            MailAttachmentHelper.downloadToCache(appContext.cacheDir, generation, attachment.name) { output ->
                                mailApi.downloadAttachment(mailId, attachment.id, output)
                            }
                        } ?: return@launch
                    if (_selectedMail.value?.id != mailId) return@launch
                    val opened = MailAttachmentHelper.open(appContext, generation, file, attachment.contentType)
                    if (!opened && generation == MailAttachmentHelper.generation) {
                        _statusMessage.tryEmit("No app found to open ${attachment.name}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Attachment download failed", e)
                    _statusMessage.tryEmit("Could not download attachment.")
                } finally {
                    _downloadingAttachmentId.value = null
                }
            }
        }
    }
