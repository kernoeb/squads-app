package com.squads.app.data

import org.json.JSONException
import org.json.JSONObject

/** How far one person has read a chat. [upTo] compares with message ids, which are epoch milliseconds. */
data class ReadMarker(
    val userId: String,
    val upTo: Long,
)

private val MESSAGE_ID_RANGE = 1_000_000_000_000L..99_999_999_999_999L

// A horizon is three numbers in no fixed order. One can be a client message id, far outside the range of message ids.
internal fun parseReadUpTo(horizon: String): Long =
    horizon
        .split(';')
        .mapNotNull { it.toLongOrNull() }
        .filter { it in MESSAGE_ID_RANGE }
        .maxOrNull() ?: 0L

internal fun parseReadMarkers(body: String): List<ReadMarker> =
    JSONObject(body).optJSONArray("consumptionhorizons")?.objects().orEmpty().map {
        ReadMarker(it.str("id").mriToObjectId(), parseReadUpTo(it.str("consumptionhorizon")))
    }

/** The marker in a live read event, or null when it names nobody. Its content is JSON inside a string. */
internal fun parseReadEvent(content: String): ReadMarker? {
    val json =
        try {
            JSONObject(content)
        } catch (_: JSONException) {
            return null
        }
    val userId = json.str("user").mriToObjectId()
    if (userId.isEmpty()) return null
    return ReadMarker(userId, parseReadUpTo(json.str("consumptionhorizon")))
}

/** The newest of your messages the other person has read. Only that one shows the eye. */
internal fun lastReadMessageId(
    messages: List<ChatMessage>,
    readUpTo: Long,
): String? = messages.lastOrNull { it.isFromMe && (it.id.toLongOrNull() ?: Long.MAX_VALUE) <= readUpTo }?.id
