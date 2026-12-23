package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class ReadReceiptsTest {
    private fun message(
        id: String,
        mine: Boolean = true,
    ) = ChatMessage(
        id = id,
        content = "text",
        senderName = "Someone",
        senderId = "someone",
        timestamp = LocalDateTime.of(2026, 12, 23, 14, 0),
        isFromMe = mine,
    )

    @Test
    fun `parseReadUpTo ignores zero and client message ids`() {
        assertEquals(1789374455465, parseReadUpTo("1789374455236;1789374455465;2002503973215354838"))
        assertEquals(1789374939080, parseReadUpTo("1789374939080;0;1789374932330"))
        assertEquals(0, parseReadUpTo(""))
    }

    @Test
    fun `parseReadMarkers reads each member`() {
        val body =
            """{"id":"19:abc","consumptionhorizons":[
               {"id":"8:orgid:alice","consumptionhorizon":"1789374455236;1789374455465;1"},
               {"id":"8:orgid:bob","consumptionhorizon":"0;0;0"}]}"""
        assertEquals(listOf(ReadMarker("alice", 1789374455465), ReadMarker("bob", 0)), parseReadMarkers(body))
        assertEquals(emptyList<ReadMarker>(), parseReadMarkers("{}"))
    }

    @Test
    fun `parseReadEvent names the reader`() {
        val content = """{"user":"8:orgid:alice","consumptionhorizon":"1789374455236;1789374455465;1"}"""
        assertEquals(ReadMarker("alice", 1789374455465), parseReadEvent(content))
        assertNull(parseReadEvent("not json"))
        assertNull(parseReadEvent("{}"))
    }

    @Test
    fun `lastReadMessageId picks your newest message behind the marker`() {
        val messages = listOf(message("1000"), message("2000"), message("2500", mine = false), message("3000"), message("local-1"))
        assertEquals("2000", lastReadMessageId(messages, 2600))
        assertEquals("3000", lastReadMessageId(messages, 3000))
        assertNull(lastReadMessageId(messages, 0))
    }
}
