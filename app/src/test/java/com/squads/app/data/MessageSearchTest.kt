package com.squads.app.data

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class MessageSearchTest {
    private fun HitSummary.bold(): List<String> = highlights.map { text.substring(it) }

    @Test
    fun `parseHitSummary turns c0 markers into bold ranges`() {
        val summary = parseHitSummary("Can we move the <c0>budget</c0> review to <c0>Friday</c0>?")
        assertEquals("Can we move the budget review to Friday?", summary.text)
        assertEquals(listOf("budget", "Friday"), summary.bold())
    }

    @Test
    fun `parseHitSummary also reads b markers`() {
        val summary = parseHitSummary("the <b>garden</b> party and <B>more</B>")
        assertEquals("the garden party and more", summary.text)
        assertEquals(listOf("garden", "more"), summary.bold())
    }

    @Test
    fun `parseHitSummary drops other tags and never reads them as markup`() {
        val summary = parseHitSummary("<span class=\"x\">plain</span> <script>alert</script> <c0>hit</c0>")
        assertEquals("plain alert hit", summary.text)
        assertEquals(listOf("hit"), summary.bold())
    }

    @Test
    fun `parseHitSummary keeps words apart across line breaks`() {
        val summary = parseHitSummary("first<br>second</p><p><b class=\"hl\">third</b>")
        assertEquals("first second third", summary.text)
        assertEquals(listOf("third"), summary.bold())
    }

    @Test
    fun `parseHitSummary decodes entities after reading the tags`() {
        val summary = parseHitSummary("it&#39;s <c0>R&amp;D</c0> &lt;b&gt;time&lt;/b&gt;")
        assertEquals("it's R&D <b>time</b>", summary.text)
        assertEquals(listOf("R&D"), summary.bold())
    }

    @Test
    fun `parseHitSummary replaces cut markers and collapses whitespace`() {
        val summary = parseHitSummary("  first part<ddd/>the\n\n<c0>plan</c0>   for   today  ")
        assertEquals("first part…the plan for today", summary.text)
        assertEquals(listOf("plan"), summary.bold())
    }

    @Test
    fun `parseHitSummary ignores unbalanced markers`() {
        assertEquals(HitSummary("a b c"), parseHitSummary("a </c0>b<c0> c"))
        assertEquals(HitSummary("open"), parseHitSummary("<b>open"))
        assertEquals(HitSummary(""), parseHitSummary("<c0></c0>"))
    }

    @Test
    fun `parseHitSummary trims spaces inside a highlight`() {
        val summary = parseHitSummary("see <c0> the  notes </c0> here")
        assertEquals("see the notes here", summary.text)
        assertEquals(listOf("the notes"), summary.bold())
    }

    @Test
    fun `messageSearchRequestBody asks for Teams messages`() {
        var n = 0
        val body = JSONObject(messageSearchRequestBody("  quarterly plan ", newId = { "id-${++n}" })!!)
        val request = body.getJSONArray("entityRequests").getJSONObject(0)
        assertEquals("Message", request.getString("entityType"))
        assertEquals("Teams", request.getJSONArray("contentSources").getString(0))
        assertEquals(1, request.getJSONArray("contentSources").length())
        assertEquals("quarterly plan", request.getJSONObject("query").getString("queryString"))
        assertEquals(0, request.getInt("from"))
        assertEquals(MESSAGE_SEARCH_PAGE_SIZE, request.getInt("size"))
        assertEquals("id-1", body.getString("cvid"))
        assertEquals("id-2", body.getString("logicalId"))
        assertEquals("powerbar", body.getJSONObject("scenario").getString("Name"))
    }

    @Test
    fun `messageSearchRequestBody uses a new random id each time`() {
        val first = JSONObject(messageSearchRequestBody("x")!!)
        val second = JSONObject(messageSearchRequestBody("x")!!)
        assertNotEquals(first.getString("cvid"), second.getString("cvid"))
        assertNotEquals(first.getString("cvid"), first.getString("logicalId"))
    }

    @Test
    fun `messageSearchRequestBody escapes quotes in the query`() {
        val body = messageSearchRequestBody("say \"hi\"")!!
        val query = JSONObject(body).getJSONArray("entityRequests").getJSONObject(0).getJSONObject("query")
        assertEquals("say \"hi\"", query.getString("queryString"))
    }

    @Test
    fun `messageSearchRequestBody is null for a blank query`() {
        assertNull(messageSearchRequestBody("   "))
    }

    private val sample =
        """
        {
          "EntitySets": [{
            "ResultSets": [{
              "Total": 5,
              "Results": [
                {
                  "HitHighlightedSummary": "Who brings the <c0>picnic</c0> blanket?",
                  "Source": {
                    "ClientConversationId": "19:aaa@thread.v2",
                    "InternetMessageId": "<1700000000001@example.test>",
                    "DateTimeSent": "2023-11-14T22:13:20.0000000Z",
                    "From": {"EmailAddress": {"Name": "Robin Hale", "Address": "robin@example.test"}},
                    "Preview": "Who brings the picnic blanket?",
                    "DisplayTo": "Sam Ortiz"
                  }
                },
                {
                  "HitHighlightedSummary": "Channel <c0>picnic</c0> post",
                  "Source": {
                    "ClientConversationId": "19:chan@thread.tacv2;messageid=1700000000000",
                    "DateTimeSent": "2023-11-14T22:00:00Z",
                    "From": {"EmailAddress": {"Name": "Sam Ortiz"}}
                  }
                },
                {
                  "Source": {
                    "ClientConversationId": "19:bbb@unq.gbl.spaces",
                    "InternetMessageId": "AAMkAGI-not-a-chat-id",
                    "DateTimeSent": "2023-11-14T22:13:25Z",
                    "From": {"EmailAddress": {"Address": "kim@example.test"}},
                    "Preview": "  plain   <b>preview</b>  "
                  }
                },
                {
                  "HitHighlightedSummary": "no source"
                },
                {
                  "Source": {"ClientConversationId": "19:ccc@thread.v2"}
                }
              ]
            }]
          }]
        }
        """.trimIndent()

    @Test
    fun `parseMessageSearchResponse reads a chat hit with highlights`() {
        val hit = parseMessageSearchResponse(sample).first()
        assertEquals("19:aaa@thread.v2", hit.chatId)
        assertEquals("1700000000001", hit.messageId)
        assertEquals(Instant.parse("2023-11-14T22:13:20Z").toEpochMilli(), hit.sentAtMillis)
        assertEquals("Robin Hale", hit.senderName)
        assertEquals("Who brings the picnic blanket?", hit.snippet.text)
        assertEquals(listOf(15..20), hit.snippet.highlights)
    }

    @Test
    fun `parseMessageSearchResponse skips channel posts and hits without a source`() {
        val hits = parseMessageSearchResponse(sample)
        assertEquals(listOf("19:aaa@thread.v2", "19:bbb@unq.gbl.spaces", "19:ccc@thread.v2"), hits.map { it.chatId })
        assertTrue(hits.none { it.chatId.contains("messageid") })
    }

    @Test
    fun `parseMessageSearchResponse falls back when fields are missing`() {
        val hits = parseMessageSearchResponse(sample)
        val noId = hits[1]
        assertNull(noId.messageId)
        assertEquals(Instant.parse("2023-11-14T22:13:25Z").toEpochMilli(), noId.sentAtMillis)
        assertEquals("kim@example.test", noId.senderName)
        // The preview is plain text: tags in it are shown as typed.
        assertEquals(HitSummary("plain <b>preview</b>"), noId.snippet)

        val bare = hits[2]
        assertNull(bare.messageId)
        assertNull(bare.sentAtMillis)
        assertNull(bare.timestamp)
        assertEquals("Unknown", bare.senderName)
        assertEquals(HitSummary(""), bare.snippet)
    }

    @Test
    fun `parseMessageSearchResponse takes the time from a numeric id when no date is given`() {
        val body =
            """{"EntitySets":[{"ResultSets":[{"Results":[
              {"Source":{"ClientConversationId":"19:x@thread.v2","InternetMessageId":"1700000000123"}}
            ]}]}]}"""
        val hit = parseMessageSearchResponse(body).single()
        assertEquals("1700000000123", hit.messageId)
        assertEquals(1700000000123L, hit.sentAtMillis)
    }

    @Test
    fun `parseMessageSearchResponse ignores an id that is not a chat service id`() {
        val body =
            """{"EntitySets":[{"ResultSets":[{"Results":[
              {"Source":{"ClientConversationId":"19:x@thread.v2","InternetMessageId":"<1700000000@example.test>"}}
            ]}]}]}"""
        val hit = parseMessageSearchResponse(body).single()
        assertNull(hit.messageId)
        assertNull(hit.sentAtMillis)
    }

    @Test
    fun `parseMessageSearchResponse returns nothing for an empty answer`() {
        assertEquals(emptyList<MessageSearchHit>(), parseMessageSearchResponse("{}"))
        assertEquals(emptyList<MessageSearchHit>(), parseMessageSearchResponse("""{"EntitySets":[{"ResultSets":[{"Total":0}]}]}"""))
    }
}
