package com.squads.app.data.repository

import com.squads.app.data.MailApi
import com.squads.app.data.MailFolder
import com.squads.app.data.MailMessage
import com.squads.app.data.db.MailDao
import com.squads.app.data.db.toDomain
import com.squads.app.data.db.toEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MailRepository
    @Inject
    constructor(
        private val mailApi: MailApi,
        private val mailDao: MailDao,
    ) {
        fun observeMail(): Flow<List<MailMessage>> = mailDao.observeMail().map { entities -> entities.map { it.toDomain() } }

        fun observeMailByFolder(folderId: String): Flow<List<MailMessage>> =
            mailDao.observeMailByFolder(folderId).map { entities -> entities.map { it.toDomain() } }

        suspend fun loadPage(
            folderId: String?,
            nextLink: String? = null,
        ): String? {
            val page = mailApi.getMailPage(folderId = folderId, nextLink = nextLink)
            val messages = page.messages.map { it.toEntity() }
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
            mailDao.updateReadStatus(messageId, isRead)
            try {
                mailApi.setRead(messageId, isRead)
            } catch (e: Exception) {
                mailDao.updateReadStatus(messageId, !isRead)
                throw e
            }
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
    }
