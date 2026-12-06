package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChatHistoryTest {
    private val prefix = "https://teams.microsoft.com/api/chatsvc/emea/v1/users/ME/conversations/19:abc/messages"

    private fun body(
        link: String?,
        messages: JSONArray = JSONArray().put(JSONObject().put("id", "1")),
    ): String {
        val json = JSONObject().put("messages", messages)
        if (link != null) json.put("_metadata", JSONObject().put("backwardLink", link))
        return json.toString()
    }

    @Test
    fun `parseOlderPageUrl returns the backward link of the same chat`() {
        val link = "$prefix?startTime=1&syncState=xyz&pageSize=200"
        assertEquals(link, parseOlderPageUrl(body(link), prefix))
    }

    @Test
    fun `parseOlderPageUrl returns null for a page without messages`() {
        assertNull(parseOlderPageUrl(body("$prefix?startTime=1&syncState=xyz", messages = JSONArray()), prefix))
    }

    @Test
    fun `parseOlderPageUrl returns null without metadata`() {
        assertNull(parseOlderPageUrl(body(null), prefix))
    }

    @Test
    fun `parseOlderPageUrl returns null for an empty link`() {
        assertNull(parseOlderPageUrl(body(""), prefix))
    }

    @Test
    fun `parseOlderPageUrl keeps only the query of a link to another host`() {
        val link = "https://emea.ng.msg.teams.microsoft.com/v1/users/ME/conversations/19%3Aabc/messages?startTime=1&syncState=xyz"
        assertEquals("$prefix?startTime=1&syncState=xyz", parseOlderPageUrl(body(link), prefix))
    }

    @Test
    fun `parseOlderPageUrl rejects a link to another chat`() {
        assertNull(
            parseOlderPageUrl(
                body("https://teams.microsoft.com/api/chatsvc/emea/v1/users/ME/conversations/19:other/messages?syncState=x"),
                prefix,
            ),
        )
    }

    @Test
    fun `parseOlderPageUrl returns null for a link without a query`() {
        assertNull(parseOlderPageUrl(body(prefix), prefix))
    }
}
