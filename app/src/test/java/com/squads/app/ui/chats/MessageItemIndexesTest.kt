package com.squads.app.ui.chats

import com.squads.app.data.ChatMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class MessageItemIndexesTest {
    private fun msg(
        id: String,
        at: LocalDateTime,
    ) = ChatMessage(id = id, content = id, senderName = "Alice", senderId = "alice", timestamp = at)

    @Test
    fun `indexes skip the spacer and one date row per day`() {
        val dec1 = LocalDateTime.of(2026, 12, 1, 9, 0)
        val dec2 = LocalDateTime.of(2026, 12, 2, 9, 0)
        // Newest first, as the chat list shows them.
        val reversed = listOf(msg("d", dec2.plusMinutes(1)), msg("c", dec2), msg("b", dec1.plusMinutes(1)), msg("a", dec1))
        // 0 spacer, 1 d, 2 c, 3 date of 2 December, 4 b, 5 a, 6 date of 1 December
        assertEquals(mapOf("d" to 1, "c" to 2, "b" to 4, "a" to 5), messageItemIndexes(reversed))
    }

    @Test
    fun `no messages gives no indexes`() {
        assertEquals(emptyMap<String, Int>(), messageItemIndexes(emptyList()))
    }
}
