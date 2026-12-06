package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class OlderMessagesTest {
    private val start = LocalDateTime.of(2026, 12, 1, 9, 0)

    private fun msg(
        id: String,
        minutes: Long = 0,
    ) = ChatMessage(id = id, content = "text $id", senderName = "Alice", senderId = "alice", timestamp = start.plusMinutes(minutes))

    private fun ids(messages: List<ChatMessage>) = messages.map { it.id }

    @Test
    fun `withOlderPage puts the older page above the shown messages`() {
        val shown = listOf(msg("3", 3), msg("4", 4))
        val page = listOf(msg("1", 1), msg("2", 2))
        assertEquals(listOf("1", "2", "3", "4"), ids(withOlderPage(shown, page)))
    }

    @Test
    fun `withOlderPage skips messages that are already shown`() {
        val shown = listOf(msg("2", 2), msg("3", 3))
        val page = listOf(msg("1", 1), msg("2", 2))
        assertEquals(listOf("1", "2", "3"), ids(withOlderPage(shown, page)))
    }

    @Test
    fun `withOlderPage skips a message repeated inside the page`() {
        val page = listOf(msg("1", 1), msg("1", 1), msg("2", 2))
        assertEquals(listOf("1", "2", "3"), ids(withOlderPage(listOf(msg("3", 3)), page)))
    }

    @Test
    fun `withOlderPage keeps local messages at the bottom`() {
        val shown = listOf(msg("2", 2), msg("${LOCAL_ID_PREFIX}a", 5))
        val page = listOf(msg("1", 1))
        assertEquals(listOf("1", "2", "${LOCAL_ID_PREFIX}a"), ids(withOlderPage(shown, page)))
    }

    @Test
    fun `withOlderPage returns the same list when the page adds nothing`() {
        val shown = listOf(msg("1", 1), msg("2", 2))
        assertSame(shown, withOlderPage(shown, listOf(msg("1", 1))))
        assertSame(shown, withOlderPage(shown, emptyList()))
    }

    @Test
    fun `a refresh after loading an older page keeps it`() {
        val shown = withOlderPage(listOf(msg("3", 3), msg("4", 4)), listOf(msg("1", 1), msg("2", 2)))
        val latest = listOf(msg("3", 3), msg("4", 4), msg("5", 5))
        assertEquals(listOf("1", "2", "3", "4", "5"), ids(withOlder(shown, latest)))
    }
}
