package com.squads.app.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MailSearchUrlTest {
    private fun parse(query: String) = MailApi.mailSearchUrl(query, 25)!!.toHttpUrl()

    @Test
    fun `mailSearchUrl quotes the term and searches all messages`() {
        val url = parse("budget review")
        assertEquals("graph.microsoft.com", url.host)
        assertEquals("/v1.0/me/messages", url.encodedPath)
        assertEquals("\"budget review\"", url.queryParameter("\$search"))
        assertEquals("25", url.queryParameter("\$top"))
    }

    @Test
    fun `mailSearchUrl encodes quotes and spaces`() {
        val raw = MailApi.mailSearchUrl("a b", 10)!!
        assertTrue(raw.contains("%22a%20b%22"), raw)
    }

    @Test
    fun `mailSearchUrl replaces quotes and backslashes in the term`() {
        assertEquals("\"say  hi  there\"", parse("say \"hi\\ there").queryParameter("\$search"))
    }

    @Test
    fun `mailSearchUrl keeps other special characters`() {
        assertEquals("\"R&D 50% +1\"", parse("R&D 50% +1").queryParameter("\$search"))
    }

    @Test
    fun `mailSearchUrl returns null when nothing is left to search`() {
        assertNull(MailApi.mailSearchUrl("  \"\\ ", 25))
    }

    @Test
    fun `mailSearchUrl does not ask for a sort order`() {
        assertNull(parse("x").queryParameter("\$orderby"))
    }
}
