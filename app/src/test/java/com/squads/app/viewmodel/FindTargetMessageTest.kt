package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage
import com.squads.app.data.toEpochMillis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class FindTargetMessageTest {
    private val start = LocalDateTime.of(2026, 12, 1, 9, 0)
    private val startMillis = start.toEpochMillis()

    private fun msg(
        id: String,
        millis: Long,
    ) = ChatMessage(id = id, content = "text", senderName = "Robin", senderId = "robin", timestamp = start.plusNanos(millis * 1_000_000))

    // Ids are the arrival time, here a little after the compose time held in the timestamp.
    private val messages =
        listOf(
            msg((startMillis + 300).toString(), 0),
            msg((startMillis + 10_300).toString(), 10_000),
            msg("local-abc", 20_000),
        )

    @Test
    fun `findTargetMessage takes the exact id first`() {
        val id = (startMillis + 10_300).toString()
        assertEquals(id, findTargetMessage(messages, MessageTarget(id, sentAtMillis = startMillis)))
    }

    @Test
    fun `findTargetMessage falls back to the closest time when the id is unknown`() {
        assertEquals(
            (startMillis + 10_300).toString(),
            findTargetMessage(messages, MessageTarget("not-here", sentAtMillis = startMillis + 9_000)),
        )
        assertEquals(
            (startMillis + 300).toString(),
            findTargetMessage(messages, MessageTarget(null, sentAtMillis = startMillis + 1_000)),
        )
    }

    @Test
    fun `findTargetMessage reads the time from the id or the timestamp`() {
        // 1.7 s from the id, 2 s from the compose time.
        assertEquals((startMillis + 300).toString(), findTargetMessage(messages, MessageTarget(sentAtMillis = startMillis + 2_000)))
        // A local copy has no time in its id: its timestamp is used.
        assertEquals("local-abc", findTargetMessage(messages, MessageTarget(sentAtMillis = startMillis + 21_500)))
    }

    @Test
    fun `findTargetMessage finds nothing outside the tolerance`() {
        assertNull(findTargetMessage(messages, MessageTarget(sentAtMillis = startMillis + 5_000)))
        assertNull(findTargetMessage(messages, MessageTarget("not-here", sentAtMillis = null)))
        assertNull(findTargetMessage(emptyList(), MessageTarget("x", startMillis)))
    }

    @Test
    fun `targetWindowShown waits for a message older than the time window`() {
        // The oldest message is 300 ms after this time: the target may be on an older page.
        assertFalse(targetWindowShown(messages, MessageTarget(sentAtMillis = startMillis + 1_000)))
        assertTrue(targetWindowShown(messages, MessageTarget(sentAtMillis = startMillis + 10_000)))
        assertTrue(targetWindowShown(messages, MessageTarget((startMillis + 300).toString(), startMillis)))
        assertFalse(targetWindowShown(messages, MessageTarget("not-here", sentAtMillis = null)))
    }
}
