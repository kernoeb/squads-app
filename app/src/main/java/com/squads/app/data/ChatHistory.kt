package com.squads.app.data

import org.json.JSONObject

/** One page of chat messages, oldest first, with the link to the page before it if there is one. */
data class ChatMessagePage(
    val messages: List<ChatMessage>,
    val olderPageUrl: String?,
)

/**
 * Reads the link to older messages from a chat service answer.
 * Returns null when there is none, or when it leaves [conversationsPrefix]: the link gets our token.
 */
internal fun parseOlderPageUrl(
    body: String,
    conversationsPrefix: String,
): String? {
    val link =
        JSONObject(body)
            .optJSONObject("_metadata")
            ?.str("backwardLink")
            .orEmpty()
    return link.takeIf { it.startsWith(conversationsPrefix) }
}
