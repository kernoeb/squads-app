package com.squads.app.viewmodel

import com.squads.app.data.ChannelMessage

/** A match in a channel: [messageId] is the thread's own id when the match is in its subject or first post. */
data class ChannelMatch(
    val threadId: String,
    val messageId: String,
) {
    val isReply: Boolean get() = messageId != threadId
}

// Matches in a channel, ignoring case, in the order the arrows walk them from the bottom of the
// screen up: threads come newest first, and inside a thread the replies sit below the first post.
internal fun findChannelMatches(
    threads: List<ChannelMessage>,
    query: String,
): List<ChannelMatch> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return threads.flatMap { thread ->
        val replies =
            thread.replies
                .asReversed()
                .filter { it.content.contains(needle, ignoreCase = true) }
                .map { ChannelMatch(thread.id, it.id) }
        val rootMatches =
            thread.subject.contains(needle, ignoreCase = true) || thread.content.contains(needle, ignoreCase = true)
        if (rootMatches) replies + ChannelMatch(thread.id, thread.id) else replies
    }
}
