package com.squads.app.data.repository

import com.squads.app.data.ChatConversation
import com.squads.app.data.ChatMessage
import com.squads.app.data.ChatMessagePage
import com.squads.app.data.HtmlParser
import com.squads.app.data.TeamsApiClient
import com.squads.app.data.db.ChatDao
import com.squads.app.data.db.toDomain
import com.squads.app.data.db.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatRepository
    @Inject
    constructor(
        private val api: TeamsApiClient,
        private val chatDao: ChatDao,
    ) {
        fun observeChats(): Flow<List<ChatConversation>> = chatDao.observeChats().map { entities -> entities.map { it.toDomain() } }

        suspend fun refreshChats(): List<ChatConversation> {
            val (chats, _) = api.getUserDetails()
            chatDao.replaceChats(chats.map { it.toEntity() })
            return chats
        }

        /** Messages saved at the last refresh, shown while the server answers. Bubbles are parsed here, off the main thread. */
        suspend fun cachedMessages(chatId: String): List<ChatMessage> {
            val entities = chatDao.getMessages(chatId)
            return withContext(Dispatchers.Default) {
                entities
                    .map { it.toDomain() }
                    .onEach { HtmlParser.messageBlocks(it.contentHtml, it.content, it.imageUrls) }
            }
        }

        suspend fun refreshMessages(chatId: String): List<ChatMessage> = refreshMessagesPage(chatId).messages

        /** Same as [refreshMessages], with the link to the page before it. */
        suspend fun refreshMessagesPage(chatId: String): ChatMessagePage {
            val page = api.getChatMessagesPage(chatId)
            chatDao.replaceMessages(chatId, page.messages.map { it.toEntity(chatId) })
            return page
        }

        suspend fun markChatAsRead(
            chatId: String,
            lastMessageId: String? = null,
        ) {
            chatDao.markChatAsRead(chatId)
            api.markChatAsRead(chatId, lastMessageId)
        }

        suspend fun insertLocalMessage(
            chatId: String,
            message: ChatMessage,
        ) {
            chatDao.insertMessages(listOf(message.toEntity(chatId)))
        }

        suspend fun deleteLocalMessage(
            chatId: String,
            messageId: String,
        ) {
            chatDao.deleteMessage(chatId, messageId)
        }
    }
