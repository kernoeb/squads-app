package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChatHistoryTest {
    private val prefix = "https://teams.microsoft.com/api/chatsvc/emea/v1/users/ME/conversations/19:abc/messages"

    private fun body(link: String?): String {
        val json = JSONObject().put("messages", JSONArray())
        if (link != null) json.put("_metadata", JSONObject().put("backwardLink", link))
        return json.toString()
    }

    @Test
    fun `parseOlderPageUrl returns the backward link of the same chat`() {
        val link = "$prefix?startTime=1&syncState=xyz&pageSize=200"
        assertEquals(link, parseOlderPageUrl(body(link), prefix))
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
    fun `parseOlderPageUrl rejects a link to another host`() {
        assertNull(parseOlderPageUrl(body("https://example.org/conversations/19:abc/messages?syncState=x"), prefix))
    }
}
