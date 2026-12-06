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

// A refresh brings only the newest page: keep the older messages loaded before it.
internal fun withOlder(
    older: List<ChatMessage>,
    latest: List<ChatMessage>,
): List<ChatMessage> {
    if (older.isEmpty()) return latest
    val latestIds = latest.mapTo(HashSet()) { it.id }
    return older.filterNot { it.id in latestIds } + latest
}
