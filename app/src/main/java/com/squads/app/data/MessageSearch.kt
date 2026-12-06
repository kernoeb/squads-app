package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.parser.Parser
import java.time.LocalDateTime

internal const val GRAPH_SEARCH_URL = "https://graph.microsoft.com/v1.0/search/query"
internal const val MESSAGE_SEARCH_PAGE_SIZE = 25

/** A chat message found by the Graph search, with its snippet split into text and matched words. */
data class MessageSearchHit(
    val chatId: String,
    val messageId: String,
    val senderName: String,
    val timestamp: LocalDateTime?,
    val snippet: HitSummary,
)

/** Plain text, and the ranges of it that matched the query. */
data class HitSummary(
    val text: String,
    val highlights: List<IntRange> = emptyList(),
)

private val HIT_MARKER = Regex("</?c0>|<ddd/>")

// Graph marks matched words with <c0>…</c0> and cut text with <ddd/>. The text between them
// is HTML-escaped: only its entities are decoded, nothing is ever read as markup.
internal fun parseHitSummary(summary: String): HitSummary {
    val text = StringBuilder()
    val highlights = mutableListOf<IntRange>()
    var openAt = -1
    var last = 0
    for (marker in HIT_MARKER.findAll(summary)) {
        text.append(Parser.unescapeEntities(summary.substring(last, marker.range.first), false))
        last = marker.range.last + 1
        when (marker.value) {
            "<c0>" -> if (openAt < 0) openAt = text.length
            "</c0>" -> {
                if (openAt in 0 until text.length) highlights += openAt until text.length
                openAt = -1
            }
            else -> text.append("…")
        }
    }
    text.append(Parser.unescapeEntities(summary.substring(last), false))
    return collapseWhitespace(text.toString(), highlights)
}

// Collapses runs of whitespace and trims, moving the highlighted ranges along with the text.
private fun collapseWhitespace(
    raw: String,
    highlights: List<IntRange>,
): HitSummary {
    val out = StringBuilder()
    val newIndex = IntArray(raw.length + 1)
    var pendingSpace = false
    raw.forEachIndexed { i, c ->
        if (c.isWhitespace()) {
            pendingSpace = out.isNotEmpty()
        } else {
            if (pendingSpace) out.append(' ')
            pendingSpace = false
        }
        newIndex[i] = out.length
        if (!c.isWhitespace()) out.append(c)
    }
    val ranges =
        highlights.mapNotNull { range ->
            var first = newIndex[range.first]
            var end = if (range.last + 1 < raw.length) newIndex[range.last + 1] else out.length
            while (first < end && out[first] == ' ') first++
            while (end > first && out[end - 1] == ' ') end--
            if (end > first) first until end else null
        }
    return HitSummary(out.toString(), ranges)
}

internal fun messageSearchRequestBody(
    query: String,
    size: Int = MESSAGE_SEARCH_PAGE_SIZE,
): String? {
    val term = query.trim()
    if (term.isEmpty()) return null
    val request =
        JSONObject()
            .put("entityTypes", JSONArray().put("chatMessage"))
            .put("query", JSONObject().put("queryString", term))
            .put("from", 0)
            .put("size", size)
    return JSONObject().put("requests", JSONArray().put(request)).toString()
}

// Channel posts cannot open in the Chats tab, so they are left out. Their chatId is the channel's.
internal fun parseMessageSearchResponse(body: String): List<MessageSearchHit> =
    (JSONObject(body).optJSONArray("value") ?: JSONArray())
        .objects()
        .flatMap { it.optJSONArray("hitsContainers")?.objects().orEmpty() }
        .flatMap { it.optJSONArray("hits")?.objects().orEmpty() }
        .mapNotNull { hit ->
            val resource = hit.optJSONObject("resource") ?: return@mapNotNull null
            val chatId = resource.str("chatId")
            val messageId = resource.str("id")
            if (chatId.isEmpty() || messageId.isEmpty()) return@mapNotNull null
            val channelId = resource.optJSONObject("channelIdentity")?.str("channelId")
            if (!channelId.isNullOrEmpty()) return@mapNotNull null
            MessageSearchHit(
                chatId = chatId,
                messageId = messageId,
                senderName =
                    resource
                        .optJSONObject("from")
                        ?.optJSONObject("emailAddress")
                        ?.str("name")
                        .orEmpty()
                        .ifEmpty { "Unknown" },
                timestamp = parseTimestamp(resource.str("createdDateTime")).takeIf { it != LocalDateTime.MIN },
                snippet = parseHitSummary(hit.str("summary")),
            )
        }.distinctBy { it.chatId to it.messageId }
