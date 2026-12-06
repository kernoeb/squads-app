package com.squads.app.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

// Top-level tab routes (back stack roots)
@Serializable
data object ChatsList : NavKey

@Serializable
data object MailList : NavKey

@Serializable
data object Calendar : NavKey

@Serializable
data object Teams : NavKey

@Serializable
data object Search : NavKey

// Detail routes (pushed onto current tab's stack)

/** A detail page that the Search tab can open in its own tab. Back from it returns to Search. */
interface SearchTarget : NavKey {
    val fromSearch: Boolean
}

/**
 * [messageId] or [sentAt], when set, name a message to scroll to and highlight once the chat opens.
 * [sentAt] is in epoch milliseconds, for a message whose id is not known.
 */
@Serializable
data class ChatDetail(
    val chatId: String,
    override val fromSearch: Boolean = false,
    val messageId: String? = null,
    val sentAt: Long? = null,
) : SearchTarget

@Serializable
data class MailDetail(
    val mailId: String,
    override val fromSearch: Boolean = false,
) : SearchTarget

@Serializable
data object Profile : NavKey
