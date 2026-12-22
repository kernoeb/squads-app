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
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
        private val folderLoads = LatestLoad(viewModelScope, _foldersLoading)

        init {
            loadFolders()
            viewModelScope.launch {
                authManager.onSessionStart().collect {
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
                    coroutineScope {
                        val foldersDeferred = async { mailRepository.getMailFolders() }
                        val inboxIdDeferred = async { mailRepository.getInboxFolderId() }
                        val folders = foldersDeferred.await()
                        val inboxId = inboxIdDeferred.await()
                        _folders.value = folders
                        if (_currentFolderId.value == null && folders.isNotEmpty()) {
                            _currentFolderId.value = inboxId ?: folders.first().id
                        }
                    }
                    refreshMail(forceRefresh = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to load folders", e)
                }
            }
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
            refreshMail(forceRefresh = true)
        }

        fun refreshMail(forceRefresh: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!forceRefresh && now - lastLoadTime < 60_000 && lastLoadTime > 0) return

            refreshes.launch {
                _error.value = null
                try {
                    nextPageLink = mailRepository.refreshMail(folderId = _currentFolderId.value)
                    _hasMore.value = nextPageLink != null
                    lastLoadTime = System.currentTimeMillis()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _error.value = e.message
                }
            }
        }

        fun loadMoreMail() {
            val link = nextPageLink ?: return
            if (_isLoadingMore.value) return
            val folderId = _currentFolderId.value
            viewModelScope.launch {
                _isLoadingMore.value = true
                try {
                    val next = mailRepository.loadMoreMail(folderId = folderId, nextLink = link)
                    if (_currentFolderId.value == folderId) {
                        nextPageLink = next
                        _hasMore.value = next != null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to load more mail", e)
                } finally {
                    _isLoadingMore.value = false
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
                        _selectedMail.value = detailDeferred.await()
                        _authToken.value = tokenDeferred.await()
                    }
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Failed to load mail detail", e)
                } finally {
                    _isDetailLoading.value = false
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
            _openMailFailed.value = false
            _selectedMail.value = null
            _authToken.value = null
        }

        fun toggleRead(mail: MailMessage) {
            val next = !mail.isRead
            if (_selectedMail.value?.id == mail.id) {
                _selectedMail.value = _selectedMail.value?.copy(isRead = next)
            }
            viewModelScope.launch {
                try {
                    mailRepository.setRead(mail.id, next)
                    _statusMessage.tryEmit(if (next) "Marked as read" else "Marked as unread")
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Toggle read failed: ${e.javaClass.simpleName}")
                    if (_selectedMail.value?.id == mail.id) {
                        _selectedMail.value = _selectedMail.value?.copy(isRead = !next)
                    }
                    _statusMessage.tryEmit("Could not update read status.")
                }
            }
        }

        fun archiveMail(
            mail: MailMessage,
            onDone: () -> Unit = {},
        ) {
            viewModelScope.launch {
                try {
                    mailRepository.moveMail(mail.id, "archive")
                    if (_selectedMail.value?.id == mail.id) clearSelection()
                    _statusMessage.tryEmit("Archived")
                    onDone()
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Archive failed: ${e.javaClass.simpleName}")
                    refreshMail(forceRefresh = true)
                    _statusMessage.tryEmit("Could not archive email.")
                }
            }
        }

        fun deleteMail(
            mail: MailMessage,
            onDone: () -> Unit = {},
        ) {
            viewModelScope.launch {
                try {
                    val isDeletedFolder =
                        _folders.value
                            .find { it.id == mail.folderId }
                            ?.displayName
                            ?.contains("Deleted", ignoreCase = true) == true
                    if (isDeletedFolder) {
                        mailRepository.deleteMail(mail.id)
                    } else {
                        mailRepository.moveMail(mail.id, "deleteditems")
                    }
                    if (_selectedMail.value?.id == mail.id) clearSelection()
                    _statusMessage.tryEmit(if (isDeletedFolder) "Deleted permanently" else "Moved to Deleted Items")
                    onDone()
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Delete failed: ${e.javaClass.simpleName}")
                    refreshMail(forceRefresh = true)
                    _statusMessage.tryEmit("Could not delete email.")
                }
            }
        }

        fun downloadAndOpenAttachment(
            context: Context,
            mailId: String,
            attachment: MailAttachment,
        ) {
            if (_downloadingAttachmentId.value != null) return
            viewModelScope.launch {
                _downloadingAttachmentId.value = attachment.id
                try {
                    val bytes = mailApi.downloadAttachment(mailId, attachment.id)
                    val opened =
                        withContext(Dispatchers.IO) {
                            MailAttachmentHelper.saveToCacheAndOpen(
                                context = context,
                                fileName = attachment.name,
                                contentType = attachment.contentType,
                                bytes = bytes,
                            )
                        }
                    if (!opened) {
                        _statusMessage.tryEmit("No app found to open ${attachment.name}")
                    }
                } catch (e: Exception) {
                    Log.w("MailViewModel", "Attachment download failed", e)
                    _statusMessage.tryEmit("Could not download attachment.")
                } finally {
                    _downloadingAttachmentId.value = null
                }
            }
        }
    }
