package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class ChatSearchTest {
    private val start = LocalDateTime.of(2026, 12, 1, 9, 0)

    private fun msg(
        id: String,
        content: String = "text $id",
        minutes: Long = 0,
    ) = ChatMessage(id = id, content = content, senderName = "Alice", senderId = "alice", timestamp = start.plusMinutes(minutes))

    @Test
    fun `findMatches ignores case and returns the newest match first`() {
        val messages =
            listOf(
                msg("1", "Lunch at noon?", 0),
                msg("2", "Sure", 1),
                msg("3", "Where for LUNCH", 2),
            )
        assertEquals(listOf("3", "1"), findMatches(messages, "lunch"))
    }

    @Test
    fun `findMatches trims the query`() {
        assertEquals(listOf("1"), findMatches(listOf(msg("1", "the report")), "  report "))
    }

    @Test
    fun `findMatches returns nothing for a blank query`() {
        assertEquals(emptyList<String>(), findMatches(listOf(msg("1", "anything")), "   "))
    }

    @Test
    fun `findMatches returns nothing when no message contains the text`() {
        assertEquals(emptyList<String>(), findMatches(listOf(msg("1", "hello")), "bye"))
    }

    @Test
    fun `withOlder puts the shown older messages before the latest page`() {
        val shown = listOf(msg("1"), msg("2"), msg("3"))
        val latest = listOf(msg("3"), msg("4"))
        assertEquals(listOf("1", "2", "3", "4"), withOlder(shown, latest).map { it.id })
    }

    @Test
    fun `withOlder keeps messages that new ones pushed out of the latest page`() {
        val shown = listOf(msg("1"), msg("2"), msg("3"), msg("4"))
        val latest = listOf(msg("4"), msg("5"))
        assertEquals(listOf("1", "2", "3", "4", "5"), withOlder(shown, latest).map { it.id })
    }

    @Test
    fun `withOlder leaves local copies to the latest page`() {
        val shown = listOf(msg("local-1"), msg("2"))
        val latest = listOf(msg("3"))
        assertEquals(listOf("2", "3"), withOlder(shown, latest).map { it.id })
    }

    @Test
    fun `withOlder returns the latest page when nothing is shown`() {
        val latest = listOf(msg("3"))
        assertEquals(latest, withOlder(emptyList(), latest))
    }
}
