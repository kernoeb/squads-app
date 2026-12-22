package com.squads.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.squads.app.data.NOTES_CHAT_ID
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chats ORDER BY id = '$NOTES_CHAT_ID' DESC, lastMessageTimeEpoch DESC")
    fun observeChats(): Flow<List<ChatConversationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChats(chats: List<ChatConversationEntity>)

    @Query("DELETE FROM chats WHERE id NOT IN (:keepIds)")
    suspend fun deleteChatsNotIn(keepIds: List<String>)

    @Transaction
    suspend fun replaceChats(chats: List<ChatConversationEntity>) {
        insertChats(chats)
        deleteChatsNotIn(chats.map { it.id })
    }

    @Query("UPDATE chats SET isUnread = 0 WHERE id = :chatId")
    suspend fun markChatAsRead(chatId: String)

    @Query("SELECT * FROM messages WHERE chatId = :chatId ORDER BY timestampEpoch")
    suspend fun getMessages(chatId: String): List<ChatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessages(messages: List<ChatMessageEntity>)

    @Query("DELETE FROM messages WHERE chatId = :chatId")
    suspend fun clearMessages(chatId: String)

    @Query("DELETE FROM messages WHERE chatId = :chatId AND id = :messageId")
    suspend fun deleteMessage(
        chatId: String,
        messageId: String,
    )

    @Transaction
    suspend fun replaceMessages(
        chatId: String,
        messages: List<ChatMessageEntity>,
    ) {
        clearMessages(chatId)
        insertMessages(messages)
    }
}

@Dao
interface MailDao {
    @Query("SELECT * FROM mail ORDER BY receivedDateTimeEpoch DESC")
    fun observeMail(): Flow<List<MailMessageEntity>>

    @Query("SELECT * FROM mail WHERE folderId = :folderId ORDER BY receivedDateTimeEpoch DESC")
    fun observeMailByFolder(folderId: String): Flow<List<MailMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMail(messages: List<MailMessageEntity>)

    @Query(
        """DELETE FROM mail WHERE folderId = :folderId
           AND (:oldest IS NULL OR receivedDateTimeEpoch > :oldest)
           AND id NOT IN (:ids)""",
    )
    suspend fun pruneMissingMail(
        folderId: String,
        oldest: Long?,
        ids: List<String>,
    )

    @Transaction
    suspend fun refreshFirstPage(
        folderId: String,
        messages: List<MailMessageEntity>,
        hasMore: Boolean,
    ) {
        // A timestamp can span pages. Only a complete folder can safely drop ties and older rows.
        if (hasMore && messages.isEmpty()) return
        val oldest = if (hasMore) messages.minOf { it.receivedDateTimeEpoch } else null
        pruneMissingMail(folderId, oldest, messages.map { it.id })
        insertMail(messages)
    }

    @Query("UPDATE mail SET isRead = :isRead WHERE id = :id")
    suspend fun updateReadStatus(
        id: String,
        isRead: Boolean,
    )

    @Query("DELETE FROM mail WHERE id = :id")
    suspend fun deleteById(id: String)
}
