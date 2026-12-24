package com.squads.app.calling.signaling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MeetingUrlParserTest {
    @Test
    fun `parses standard meetup-join URL with context JSON`() {
        val url =
            "https://teams.microsoft.com/l/meetup-join/" +
                "19%3ameeting_abc123%40thread.v2/0" +
                "?context=%7b%22Tid%22%3a%22tenant-1%22%2c%22Oid%22%3a%22org-1%22%7d"
        val parsed = MeetingUrlParser.parse(url)
        assertTrue(parsed is ParsedMeetingUrl.Direct)
        val target = (parsed as ParsedMeetingUrl.Direct).target
        assertEquals("19:meeting_abc123@thread.v2", target.threadId)
        assertEquals("0", target.messageId)
        assertEquals("tenant-1", target.tenantId)
        assertEquals("org-1", target.organizerId)
    }

    @Test
    fun `parses short meet URL with passcode`() {
        val url = "https://teams.microsoft.com/meet/234567890123?p=secretPass"
        val parsed = MeetingUrlParser.parse(url)
        assertTrue(parsed is ParsedMeetingUrl.ByCode)
        val byCode = parsed as ParsedMeetingUrl.ByCode
        assertEquals("234567890123", byCode.meetingCode)
        assertEquals("secretPass", byCode.passcode)
    }

    @Test
    fun `returns null for non-Teams meeting links`() {
        assertNull(MeetingUrlParser.parse("https://zoom.us/j/123456789"))
        assertNull(MeetingUrlParser.parse("https://meet.google.com/abc-defg-hij"))
    }
}
