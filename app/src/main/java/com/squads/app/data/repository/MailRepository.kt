package com.squads.app.data.repository

import android.os.SystemClock
import com.squads.app.data.MailApi
import com.squads.app.data.MailFolder
import com.squads.app.data.MailMessage
import com.squads.app.data.db.MailDao
import com.squads.app.data.db.toDomain
import com.squads.app.data.db.toEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MailRepository
    @Inject
    constructor(
        private val mailApi: MailApi,
        private val mailDao: MailDao,
    ) {
        private class ReadChange(
            val isRead: Boolean,
            val at: Long,
        )

        // Outlook can list the old read state for a moment after a change.
        private val readChanges = ConcurrentHashMap<String, ReadChange>()

        fun observeMail(): Flow<List<MailMessage>> = mailDao.observeMail().map { entities -> entities.map { it.toDomain() } }

        fun observeMailByFolder(folderId: String): Flow<List<MailMessage>> =
            mailDao.observeMailByFolder(folderId).map { entities -> entities.map { it.toDomain() } }

        suspend fun loadPage(
            folderId: String?,
            nextLink: String? = null,
        ): String? {
            val page = mailApi.getMailPage(folderId = folderId, nextLink = nextLink)
            val messages = page.messages.map { withRecentReadChange(it).toEntity() }
            val hasMore = page.nextLink != null
            when {
                folderId == null -> mailDao.insertMail(messages)
                nextLink == null -> mailDao.refreshFirstPage(folderId, messages, hasMore)
                else -> mailDao.insertOlderPage(folderId, messages, hasMore)
            }
            return page.nextLink
        }

        suspend fun setRead(
            messageId: String,
            isRead: Boolean,
        ) {
            readChanges[messageId] = ReadChange(isRead, SystemClock.elapsedRealtime())
            mailDao.updateReadStatus(messageId, isRead)
            try {
                mailApi.setRead(messageId, isRead)
            } catch (e: Exception) {
                readChanges.remove(messageId)
                mailDao.updateReadStatus(messageId, !isRead)
                throw e
            }
        }

        private fun withRecentReadChange(mail: MailMessage): MailMessage {
            val change = readChanges[mail.id] ?: return mail
            if (SystemClock.elapsedRealtime() - change.at > READ_CHANGE_GRACE_MS) {
                readChanges.remove(mail.id)
                return mail
            }
            return mail.copy(isRead = change.isRead)
        }

        suspend fun deleteMail(messageId: String) {
            mailApi.deleteMail(messageId)
            mailDao.deleteById(messageId)
        }

        suspend fun moveMail(
            messageId: String,
            destinationFolderId: String,
        ) {
            mailApi.moveMail(messageId, destinationFolderId)
            // Graph assigns a new id in the destination. Its next refresh fetches the new row.
            mailDao.deleteById(messageId)
        }

        suspend fun getMailFolders(): List<MailFolder> = mailApi.getMailFolders()

        private companion object {
            const val READ_CHANGE_GRACE_MS = 60_000L
        }
    }
