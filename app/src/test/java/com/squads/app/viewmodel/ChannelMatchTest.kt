package com.squads.app.viewmodel

import com.squads.app.data.ChannelMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class ChannelMatchTest {
    private val start = LocalDateTime.of(2026, 12, 1, 9, 0)

    private fun post(
        id: String,
        content: String,
        subject: String = "",
        replies: List<ChannelMessage> = emptyList(),
    ) = ChannelMessage(id = id, content = content, subject = subject, senderName = "Robin", timestamp = start, replies = replies)

    // Newest thread first, as the channel list holds them.
    private val threads =
        listOf(
            post(
                "t1",
                "Who has the projector key?",
                subject = "Room booking",
                replies = listOf(post("t1r1", "I think the key is at the desk"), post("t1r2", "Found the KEY")),
            ),
            post("t2", "Lunch on Friday", replies = listOf(post("t2r1", "Count me in"))),
            post("t3", "Spare key for the bike shed", subject = "Key rota"),
        )

    @Test
    fun `findChannelMatches walks replies from the newest, then the first post, then older threads`() {
        assertEquals(
            listOf(
                ChannelMatch("t1", "t1r2"),
                ChannelMatch("t1", "t1r1"),
                ChannelMatch("t1", "t1"),
                ChannelMatch("t3", "t3"),
            ),
            findChannelMatches(threads, "key"),
        )
    }

    @Test
    fun `findChannelMatches matches the subject and counts a thread once`() {
        assertEquals(listOf(ChannelMatch("t1", "t1")), findChannelMatches(threads, "room BOOKING"))
        assertEquals(listOf(ChannelMatch("t3", "t3")), findChannelMatches(threads, "rota"))
    }

    @Test
    fun `findChannelMatches finds a reply when the first post does not match`() {
        val matches = findChannelMatches(threads, " count me ")
        assertEquals(listOf(ChannelMatch("t2", "t2r1")), matches)
        assertTrue(matches.single().isReply)
        assertFalse(ChannelMatch("t2", "t2").isReply)
    }

    @Test
    fun `findChannelMatches returns nothing for a blank query or no match`() {
        assertEquals(emptyList<ChannelMatch>(), findChannelMatches(threads, "  "))
        assertEquals(emptyList<ChannelMatch>(), findChannelMatches(threads, "holiday"))
    }
}
