package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.parser.Parser
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

internal const val SUBSTRATE_SEARCH_URL = "https://substrate.office.com/search/api/v2/query"
internal const val MESSAGE_SEARCH_PAGE_SIZE = 25

/**
 * A chat message found by the Teams search, with its snippet split into text and matched words.
 * [messageId] is the chat service id when the search gives one. [sentAtMillis] helps find the message
 * when it does not: chat service ids are the arrival time in epoch milliseconds.
 */
data class MessageSearchHit(
    val chatId: String,
    val messageId: String?,
    val sentAtMillis: Long?,
    val senderName: String,
    val snippet: HitSummary,
) {
    val timestamp: LocalDateTime?
        get() = sentAtMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }
}

/** Plain text, and the ranges of it that matched the query. */
data class HitSummary(
    val text: String,
    val highlights: List<IntRange> = emptyList(),
)

private val HIT_TAG = Regex("</?[A-Za-z][^<>]*>")
private val HIGHLIGHT_TAGS = setOf("c0", "b")
private const val CUT_TAG = "ddd"
private val BREAK_TAGS = setOf("br", "p", "div", "li")

// Chat service ids are the arrival time in epoch milliseconds: 13 digits until the year 2286.
private val CHAT_SERVICE_ID = Regex("^<?(\\d{13})(@[^>]*)?>?$")
private const val CHANNEL_POST_MARK = ";messageid="

// Matched words come inside <c0>…</c0> or <b>…</b>, and cut text as <ddd/>. Other tags are dropped.
// The text between tags is HTML-escaped: only its entities are decoded, never read as markup.
internal fun parseHitSummary(summary: String): HitSummary {
    val text = StringBuilder()
    val highlights = mutableListOf<IntRange>()
    var openAt = -1
    var last = 0
    for (tag in HIT_TAG.findAll(summary)) {
        text.append(Parser.unescapeEntities(summary.substring(last, tag.range.first), false))
        last = tag.range.last + 1
        val closing = tag.value.startsWith("</")
        val name = tag.value.trimStart('<', '/').takeWhile { it.isLetterOrDigit() }
        when (name.lowercase()) {
            in HIGHLIGHT_TAGS ->
                if (!closing) {
                    if (openAt < 0) openAt = text.length
                } else {
                    if (openAt in 0 until text.length) highlights += openAt until text.length
                    openAt = -1
                }
            CUT_TAG -> text.append("…")
            // A line break must not glue the words on each side together.
            in BREAK_TAGS -> text.append(' ')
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
    newId: () -> String = { UUID.randomUUID().toString() },
): String? {
    val term = query.trim()
    if (term.isEmpty()) return null
    val request =
        JSONObject()
            .put("entityType", "Message")
            .put("contentSources", JSONArray().put("Teams"))
            .put("query", JSONObject().put("queryString", term))
            .put("size", size)
            .put("from", 0)
    return JSONObject()
        .put("entityRequests", JSONArray().put(request))
        .put("cvid", newId())
        .put("logicalId", newId())
        .put("scenario", JSONObject().put("Name", "powerbar"))
        .toString()
}

// Channel posts cannot open in the Chats tab, so they are left out.
internal fun parseMessageSearchResponse(body: String): List<MessageSearchHit> =
    (JSONObject(body).optJSONArray("EntitySets") ?: JSONArray())
        .objects()
        .flatMap { it.optJSONArray("ResultSets")?.objects().orEmpty() }
        .flatMap { it.optJSONArray("Results")?.objects().orEmpty() }
        .mapNotNull { hit ->
            val source = hit.optJSONObject("Source") ?: return@mapNotNull null
            val chatId = source.str("ClientConversationId")
            if (chatId.isEmpty() || CHANNEL_POST_MARK in chatId) return@mapNotNull null
            val messageId = CHAT_SERVICE_ID.find(source.str("InternetMessageId").trim())?.groupValues?.get(1)
            val sentAt = parseEpochMillis(source.str("DateTimeSent"))
            val email = source.optJSONObject("From")?.optJSONObject("EmailAddress")
            val summary = hit.str("HitHighlightedSummary")
            MessageSearchHit(
                chatId = chatId,
                messageId = messageId,
                sentAtMillis = sentAt ?: messageId?.toLongOrNull(),
                senderName =
                    email
                        ?.str("Name")
                        .orEmpty()
                        .ifEmpty { email?.str("Address").orEmpty() }
                        .ifEmpty { "Unknown" },
                snippet =
                    if (summary.isNotBlank()) {
                        parseHitSummary(summary)
                    } else {
                        collapseWhitespace(source.str("Preview"), emptyList())
                    },
            )
        }.distinctBy { Triple(it.chatId, it.messageId, it.sentAtMillis) }

// Read as an instant: a local time is ambiguous for the hour when clocks go back.
private fun parseEpochMillis(ts: String): Long? =
    try {
        Instant.parse(ts.trim()).toEpochMilli()
    } catch (_: DateTimeParseException) {
        parseTimestamp(ts).takeIf { it != LocalDateTime.MIN }?.toEpochMillis()
    }
