package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage
import com.squads.app.data.HtmlParser
import com.squads.app.data.Reaction
import com.squads.app.data.escapeForTeamsHtml

// Your reaction [key] added to [msg], or taken back if it is already yours.
internal fun ChatMessage.withReactionToggled(
    key: String,
    emoji: String,
): ChatMessage {
    val existing = reactions.firstOrNull { it.key == key }
    val updated =
        when {
            existing == null -> reactions + Reaction(emoji = emoji, count = 1, key = key, mine = true)
            existing.mine && existing.count <= 1 -> reactions - existing
            existing.mine -> reactions.map { if (it === existing) it.copy(count = it.count - 1, mine = false) else it }
            else -> reactions.map { if (it === existing) it.copy(count = it.count + 1, mine = true) else it }
        }
    return copy(reactions = updated)
}

internal fun ChatMessage.hasMyReaction(key: String): Boolean = reactions.any { it.key == key && it.mine }

// Only your own sent text can be edited: an edit is plain text, and would drop mentions, links and formatting.
// Images and attached files are kept.
fun ChatMessage.canEdit(): Boolean =
    isFromMe &&
        !id.startsWith(LOCAL_ID_PREFIX) &&
        content.isNotBlank() &&
        !HtmlParser.hasRichContent(contentHtml)

fun ChatMessage.canDelete(): Boolean = isFromMe && !id.startsWith(LOCAL_ID_PREFIX)

// True when files are attached next to the text. A picture sent as a file is one too: its URL is not in the HTML.
internal fun ChatMessage.hasAttachedFiles(): Boolean =
    fileNoticesHtml.isNotBlank() || imageUrls.size > HtmlParser.parseMessage(contentHtml).imageUrls.size

// The new HTML of an edited message. It keeps the reply quote and the images, which the text field does not show.
internal fun editedHtml(
    original: ChatMessage,
    text: String,
): String {
    val escaped = text.escapeForTeamsHtml()
    val quote = HtmlParser.replyQuoteHtml(original.contentHtml).orEmpty()
    val (before, after) = HtmlParser.imagesAroundText(original.contentHtml)
    if (quote.isEmpty() && before.isEmpty() && after.isEmpty()) return escaped
    return "$quote$before<p>$escaped</p>$after"
}

/** The actions on one message that Teams has not all answered yet. */
internal class PendingActions(
    message: ChatMessage,
) {
    // The message as Teams has it, null once deleted.
    private var confirmed: ChatMessage? = message
    private var running = 0
    private var failed = false

    var shown: ChatMessage? = message
        private set

    /** What to put back after the last action, or null when Teams accepted them all. */
    val toRestore: ChatMessage? get() = confirmed.takeIf { failed }

    fun start(
        current: ChatMessage,
        change: (ChatMessage) -> ChatMessage?,
    ): ChatMessage? {
        // A refresh has replaced the message since the last action.
        if (current != shown) confirmed = current
        running++
        shown = change(current)
        return shown
    }

    /** Returns true when no other action is waiting. */
    fun finish(
        change: (ChatMessage) -> ChatMessage?,
        accepted: Boolean,
    ): Boolean {
        if (accepted) confirmed = confirmed?.let(change) else failed = true
        running--
        return running == 0
    }
}
