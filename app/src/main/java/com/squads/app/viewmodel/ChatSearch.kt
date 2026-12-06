package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage

// The search in a chat stops loading older pages once this many messages are shown.
internal const val CHAT_SEARCH_MESSAGE_CAP = 600

// Ids of the messages whose text contains the query, ignoring case. Newest first,
// so the first match is the one closest to where the chat opens.
internal fun findMatches(
    messages: List<ChatMessage>,
    query: String,
): List<String> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return messages
        .asReversed()
        .filter { it.content.contains(needle, ignoreCase = true) }
        .map { it.id }
}

// A refresh brings only the newest page. Keep the shown messages from before it, including
// those that new messages pushed out of it, or a gap opens above the newest page.
internal fun withOlder(
    shown: List<ChatMessage>,
    latest: List<ChatMessage>,
): List<ChatMessage> {
    val latestIds = latest.mapTo(HashSet()) { it.id }
    val firstInLatest = shown.indexOfFirst { it.id in latestIds }
    val before = if (firstInLatest < 0) shown else shown.subList(0, firstInLatest)
    return before.filterNot { it.id.startsWith(LOCAL_ID_PREFIX) || it.id in latestIds } + latest
}
