package com.squads.app.viewmodel

import com.squads.app.data.ChatConversation
import com.squads.app.data.HitSummary
import com.squads.app.data.MessageSearchHit
import com.squads.app.data.SearchResultType
import com.squads.app.data.toEpochMillis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class MessageResultsTest {
    private val now = LocalDateTime.of(2026, 12, 1, 9, 0)

    private fun hit(
        chatId: String,
        id: String,
    ) = MessageSearchHit(chatId, id, now.toEpochMillis(), "Robin Hale", HitSummary("lunch plans", listOf(0..4)))

    private val chats = listOf(ChatConversation("chat-1", "Garden club", "", now))

    @Test
    fun `messageResults names the chat and keeps the highlights`() {
        val result = messageResults(listOf(hit("chat-1", "m1")), chats).single()
        assertEquals(SearchResultType.MESSAGE, result.type)
        assertEquals("Robin Hale", result.title)
        assertEquals("Garden club", result.subtitle)
        assertEquals("lunch plans", result.preview)
        assertEquals("m1", result.id)
        assertEquals("chat-1", result.chatId)
        assertEquals(now, result.timestamp)
        assertEquals(now.toEpochMillis(), result.sentAtMillis)
        assertEquals(listOf(0..4), result.previewHighlights)
    }

    @Test
    fun `messageResults drops hits from chats the app cannot open`() {
        assertTrue(messageResults(listOf(hit("chat-9", "m1")), chats).isEmpty())
    }

    @Test
    fun `messageResults leaves the id empty when the search gave none`() {
        assertEquals("", messageResults(listOf(hit("chat-1", "m1").copy(messageId = null)), chats).single().id)
    }

    @Test
    fun `messageResults keeps every hit when the chat list failed`() {
        val result = messageResults(listOf(hit("chat-9", "m1")), null).single()
        assertEquals("Chat", result.subtitle)
    }
}
