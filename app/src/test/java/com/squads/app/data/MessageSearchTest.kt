package com.squads.app.data

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MessageSearchTest {
    private fun HitSummary.bold(): List<String> = highlights.map { text.substring(it) }

    @Test
    fun `parseHitSummary turns markers into bold ranges`() {
        val summary = parseHitSummary("Can we move the <c0>budget</c0> review to <c0>Friday</c0>?")
        assertEquals("Can we move the budget review to Friday?", summary.text)
        assertEquals(listOf("budget", "Friday"), summary.bold())
    }

    @Test
    fun `parseHitSummary keeps other tags as plain text`() {
        val summary = parseHitSummary("<b>not bold</b> <script>x</script> <c0>hit</c0>")
        assertEquals("<b>not bold</b> <script>x</script> hit", summary.text)
        assertEquals(listOf("hit"), summary.bold())
    }

    @Test
    fun `parseHitSummary decodes entities and keeps highlights on the decoded text`() {
        val summary = parseHitSummary("it&#39;s <c0>R&amp;D</c0> &lt;b&gt; time")
        assertEquals("it's R&D <b> time", summary.text)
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
        assertEquals(HitSummary("open"), parseHitSummary("<c0>open"))
        assertEquals(HitSummary(""), parseHitSummary("<c0></c0>"))
    }

    @Test
    fun `parseHitSummary trims spaces inside a highlight`() {
        val summary = parseHitSummary("see <c0> the  notes </c0> here")
        assertEquals("see the notes here", summary.text)
        assertEquals(listOf("the notes"), summary.bold())
    }

    @Test
    fun `messageSearchRequestBody asks for chat messages`() {
        val body = JSONObject(messageSearchRequestBody("  quarterly plan ")!!)
        val request = body.getJSONArray("requests").getJSONObject(0)
        assertEquals(1, request.getJSONArray("entityTypes").length())
        assertEquals("chatMessage", request.getJSONArray("entityTypes").getString(0))
        assertEquals("quarterly plan", request.getJSONObject("query").getString("queryString"))
        assertEquals(0, request.getInt("from"))
        assertEquals(MESSAGE_SEARCH_PAGE_SIZE, request.getInt("size"))
    }

    @Test
    fun `messageSearchRequestBody escapes quotes in the query`() {
        val body = messageSearchRequestBody("say \"hi\"")!!
        val query = JSONObject(body).getJSONArray("requests").getJSONObject(0).getJSONObject("query")
        assertEquals("say \"hi\"", query.getString("queryString"))
    }

    @Test
    fun `messageSearchRequestBody is null for a blank query`() {
        assertNull(messageSearchRequestBody("   "))
    }

    private val sample =
        """
        {
          "value": [{
            "searchTerms": ["picnic"],
            "hitsContainers": [{
              "total": 4,
              "moreResultsAvailable": false,
              "hits": [
                {
                  "hitId": "h1",
                  "rank": 1,
                  "summary": "Who brings the <c0>picnic</c0> blanket?",
                  "resource": {
                    "@odata.type": "#microsoft.graph.chatMessage",
                    "id": "1700000000001",
                    "createdDateTime": "2026-11-20T10:15:00Z",
                    "from": {"emailAddress": {"name": "Robin Hale", "address": "robin@example.test"}},
                    "channelIdentity": {},
                    "chatId": "19:aaa@thread.v2"
                  }
                },
                {
                  "hitId": "h2",
                  "rank": 2,
                  "summary": "Channel <c0>picnic</c0> post",
                  "resource": {
                    "id": "1700000000002",
                    "createdDateTime": "2026-11-19T08:00:00Z",
                    "from": {"emailAddress": {"name": "Sam Ortiz"}},
                    "channelIdentity": {"teamId": "t1", "channelId": "19:chan@thread.tacv2"},
                    "chatId": "19:chan@thread.tacv2"
                  }
                },
                {
                  "hitId": "h3",
                  "rank": 3,
                  "summary": "<c0>Picnic</c0>!",
                  "resource": {
                    "id": "1700000000003",
                    "chatId": "19:bbb@unq.gbl.spaces"
                  }
                },
                {
                  "hitId": "h1-again",
                  "summary": "duplicate",
                  "resource": {"id": "1700000000001", "chatId": "19:aaa@thread.v2"}
                }
              ]
            }]
          }]
        }
        """.trimIndent()

    @Test
    fun `parseMessageSearchResponse reads chat hits`() {
        val hits = parseMessageSearchResponse(sample)
        assertEquals(2, hits.size)

        val first = hits[0]
        assertEquals("19:aaa@thread.v2", first.chatId)
        assertEquals("1700000000001", first.messageId)
        assertEquals("Robin Hale", first.senderName)
        assertNotNull(first.timestamp)
        assertEquals("Who brings the picnic blanket?", first.snippet.text)
        assertEquals(listOf(15..20), first.snippet.highlights)
    }

    @Test
    fun `parseMessageSearchResponse skips channel posts and fills missing fields`() {
        val hits = parseMessageSearchResponse(sample)
        assertTrue(hits.none { it.messageId == "1700000000002" })
        val last = hits[1]
        assertEquals("1700000000003", last.messageId)
        assertEquals("Unknown", last.senderName)
        assertNull(last.timestamp)
    }

    @Test
    fun `parseMessageSearchResponse returns nothing for an empty answer`() {
        assertEquals(emptyList<MessageSearchHit>(), parseMessageSearchResponse("{}"))
        assertEquals(emptyList<MessageSearchHit>(), parseMessageSearchResponse("""{"value":[{"hitsContainers":[{"total":0}]}]}"""))
    }
}
