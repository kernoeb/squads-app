package com.squads.app.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** One page of chat messages, oldest first, with the link to the page before it if there is one. */
data class ChatMessagePage(
    val messages: List<ChatMessage>,
    val olderPageUrl: String?,
)

// The link to older messages, rebuilt on [messagesUrl], or null when there is none, the page is empty or the link is for another chat.
// Teams may answer with its own regional host: only the paging query is kept, so our token stays on our host.
internal fun parseOlderPageUrl(
    body: String,
    messagesUrl: String,
): String? {
    val json = JSONObject(body)
    // Checked on the raw page: a page of hidden events shows nothing, yet older messages may come before it.
    if ((json.optJSONArray("messages")?.length() ?: 0) == 0) return null
    val link =
        json
            .optJSONObject("_metadata")
            ?.str("backwardLink")
            ?.toHttpUrlOrNull() ?: return null
    if (link.pathSegments.takeLast(3) != messagesUrl.toHttpUrl().pathSegments.takeLast(3)) return null
    val query = link.encodedQuery?.takeIf { it.isNotEmpty() } ?: return null
    return "$messagesUrl?$query"
}
