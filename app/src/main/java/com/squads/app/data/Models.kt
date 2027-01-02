package com.squads.app.data

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// ─── Chat models ────────────────────────────────────────────────

const val NOTES_CHAT_ID = "48:notes"

data class ChatConversation(
    val id: String,
    val title: String,
    val lastMessage: String,
    val lastMessageTime: LocalDateTime,
    val isOneOnOne: Boolean = true,
    val isUnread: Boolean = false,
    val avatarUrl: String? = null,
    val memberCount: Int = 2,
    val memberId: String? = null, // Other person's objectId for 1:1 chats (used for photo lookup)
    val memberIds: List<String> = emptyList(), // First 2 other members for group avatar
    val memberNames: List<String> = emptyList(), // Names matching memberIds for fallback initials
)

data class ChatMessage(
    val id: String,
    val content: String,
    val contentHtml: String = "",
    val senderName: String,
    val senderId: String,
    val senderObjectId: String = "",
    val timestamp: LocalDateTime,
    val isFromMe: Boolean = false,
    val reactions: List<Reaction> = emptyList(),
    val imageUrls: List<String> = emptyList(),
    val replyToName: String? = null,
    val replyToPreview: String? = null,
    val isEdited: Boolean = false,
    // The id this app sent with the message. Teams echoes it back, so a sent message
    // can be matched to its local copy. Not stored in Room.
    val clientMessageId: String = "",
    val fileNoticesHtml: String = "",
)

data class Reaction(
    val emoji: String,
    val count: Int,
    val imageUrl: String? = null,
    // As Teams stores it: "like" for a built-in, "<name>;<object id>" for a custom emote.
    val key: String = "",
    val mine: Boolean = false,
)

// Teams' own quick reactions, in its order.
val QUICK_REACTIONS =
    listOf(
        "like" to "👍",
        "heart" to "❤️",
        "laugh" to "😆",
        "surprised" to "😮",
        "sad" to "😢",
        "angry" to "😡",
    )

// ─── Mail models ────────────────────────────────────────────────

data class MailFolder(
    val id: String,
    val displayName: String,
    val unreadItemCount: Int = 0,
    val parentFolderId: String? = null,
    val childFolderCount: Int = 0,
    val depth: Int = 0,
)

data class MailAttachment(
    val id: String,
    val name: String,
    val contentType: String = "application/octet-stream",
    val size: Long = 0L,
    val isInline: Boolean = false,
)

data class MailPage(
    val messages: List<MailMessage>,
    val nextLink: String? = null,
)

data class MailMessage(
    val id: String,
    val subject: String,
    val bodyPreview: String,
    val body: String = "",
    val fromName: String,
    val fromAddress: String,
    val toRecipients: List<String> = emptyList(),
    val receivedDateTime: LocalDateTime,
    val isRead: Boolean = true,
    val isDraft: Boolean = false,
    val hasAttachments: Boolean = false,
    val importance: MailImportance = MailImportance.NORMAL,
    val folderId: String = "",
    val attachments: List<MailAttachment> = emptyList(),
)

enum class EventResponse(
    val graphAction: String,
    val statusValue: String,
) {
    ACCEPT("accept", "accepted"),
    TENTATIVE("tentativelyAccept", "tentativelyAccepted"),
    DECLINE("decline", "declined"),
}

enum class MailImportance {
    LOW,
    NORMAL,
    HIGH,
    ;

    companion object {
        fun fromString(value: String): MailImportance = entries.find { it.name.equals(value, ignoreCase = true) } ?: NORMAL
    }
}

// ─── Calendar models ────────────────────────────────────────────

data class CalendarEvent(
    val id: String,
    val subject: String,
    val startTime: LocalDateTime,
    val endTime: LocalDateTime,
    val location: String? = null,
    val organizerName: String,
    val isOnlineMeeting: Boolean = false,
    val meetingUrl: String? = null,
    val isAllDay: Boolean = false,
    val isCancelled: Boolean = false,
    val responseStatus: String = "none", // accepted, declined, tentativelyAccepted, none
    val attendees: List<EventAttendee> = emptyList(),
)

data class EventAttendee(
    val name: String,
    val email: String,
    val response: String = "none",
)

// ─── Teams models ───────────────────────────────────────────────

data class Team(
    val id: String,
    val displayName: String,
    val groupId: String = "",
    val channels: List<Channel> = emptyList(),
)

data class Channel(
    val id: String,
    val displayName: String,
)

data class ChannelMessage(
    val id: String,
    val content: String,
    val subject: String = "",
    val senderName: String,
    val senderObjectId: String = "",
    val senderPhotoUrl: String? = null,
    val timestamp: LocalDateTime,
    val reactions: List<Reaction> = emptyList(),
    val replies: List<ChannelMessage> = emptyList(),
) {
    val replyCount: Int get() = replies.size
    val isBot: Boolean get() = senderObjectId.startsWith(BOT_MRI_PREFIX)
    val botAppId: String get() = senderObjectId.removePrefix(BOT_MRI_PREFIX)
}

private const val BOT_MRI_PREFIX = "28:"

// ─── User models ────────────────────────────────────────────────

data class UserProfile(
    val id: String,
    val displayName: String,
    val email: String,
    val jobTitle: String? = null,
)

enum class PresenceAvailability(
    val displayName: String,
) {
    Available("Available"),
    AvailableIdle("Available"),
    Busy("Busy"),
    BusyIdle("Busy"),
    DoNotDisturb("Do not disturb"),
    Away("Away"),
    BeRightBack("Away"),
    Offline("Offline"),
    Unknown("Unknown"),
    ;

    val isOnline: Boolean get() = this != Offline && this != Unknown

    companion object {
        fun fromString(value: String): PresenceAvailability = entries.find { it.name.equals(value, ignoreCase = true) } ?: Unknown
    }
}

// ─── Search models ──────────────────────────────────────────────

data class SearchResult(
    val type: SearchResultType,
    val title: String,
    val subtitle: String,
    val preview: String,
    val id: String,
    // For a message: the chat it belongs to, when it was sent, and the matched words in the preview.
    // Its id may be empty: the message is then found by [sentAtMillis].
    val chatId: String = "",
    val timestamp: LocalDateTime? = null,
    val sentAtMillis: Long? = null,
    val previewHighlights: List<IntRange> = emptyList(),
)

enum class SearchResultType { CHAT, MESSAGE, MAIL, CALENDAR }

// ─── Helpers ────────────────────────────────────────────────────

fun LocalDateTime.toRelativeTime(): String {
    val now = LocalDateTime.now()
    val diffMinutes =
        java.time.Duration
            .between(this, now)
            .toMinutes()
    return when {
        diffMinutes < 1 -> "now"
        diffMinutes < 60 -> "${diffMinutes}m"
        diffMinutes < 1440 -> "${diffMinutes / 60}h"
        diffMinutes < 10080 -> "${diffMinutes / 1440}d"
        else -> format(DateTimeFormatter.ofPattern("MMM d"))
    }
}

fun LocalDateTime.toTimeString(): String = format(DateTimeFormatter.ofPattern("HH:mm"))

fun LocalDateTime.toDateTimeString(): String = format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))

fun graphProfilePhotoUrl(userId: String): String? =
    userId
        .takeIf { it.isNotEmpty() && !it.startsWith(BOT_MRI_PREFIX) }
        ?.let { "https://graph.microsoft.com/v1.0/users/$it/photo/\$value" }

fun graphGroupPhotoUrl(groupId: String): String? =
    groupId.takeIf { it.isNotEmpty() }?.let { "https://graph.microsoft.com/v1.0/groups/$it/photo/\$value" }

fun String.mriToObjectId(): String = removePrefix("8:orgid:").removePrefix("8:lync:")

fun LocalDateTime.toEpochMillis(): Long =
    try {
        atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    } catch (_: ArithmeticException) {
        0L
    }

fun Long.toLocalDateTime(): LocalDateTime = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(this), java.time.ZoneId.systemDefault())
