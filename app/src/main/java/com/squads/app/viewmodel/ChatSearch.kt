package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage
import com.squads.app.data.toEpochMillis
import kotlin.math.abs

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

// Teams may send the time a little apart from the id, which is the arrival time.
internal const val MESSAGE_TIME_TOLERANCE_MS = 2_000L

/** A message to find in a chat: by its id when known, else by the time it was sent. */
data class MessageTarget(
    val messageId: String? = null,
    val sentAtMillis: Long? = null,
)

// The id equal to the target's id, else the message closest to the target's time, within the tolerance.
// A chat service id is the arrival time in milliseconds, so it counts as a time too.
internal fun findTargetMessage(
    messages: List<ChatMessage>,
    target: MessageTarget,
): String? {
    target.messageId?.let { id -> messages.firstOrNull { it.id == id }?.let { return it.id } }
    val sentAt = target.sentAtMillis ?: return null
    return messages
        .map { msg ->
            val byId = msg.id.toLongOrNull()?.let { abs(it - sentAt) } ?: Long.MAX_VALUE
            msg.id to minOf(byId, abs(msg.timestamp.toEpochMillis() - sentAt))
        }.filter { (_, gap) -> gap <= MESSAGE_TIME_TOLERANCE_MS }
        .minByOrNull { (_, gap) -> gap }
        ?.first
}

// True once no older page can hold a closer match: the exact id is shown, or a shown message is
// older than the whole time window. Until then, a match at the top of the list may be the wrong one.
internal fun targetWindowShown(
    messages: List<ChatMessage>,
    target: MessageTarget,
): Boolean {
    target.messageId?.let { id -> if (messages.any { it.id == id }) return true }
    val sentAt = target.sentAtMillis ?: return false
    return messages.any { msg ->
        val byId = msg.id.toLongOrNull() ?: Long.MIN_VALUE
        maxOf(byId, msg.timestamp.toEpochMillis()) < sentAt - MESSAGE_TIME_TOLERANCE_MS
    }
}
