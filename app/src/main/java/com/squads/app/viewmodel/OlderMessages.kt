package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage

// Puts an older page above the shown messages. Pages can overlap, so messages already shown are skipped.
internal fun withOlderPage(
    shown: List<ChatMessage>,
    page: List<ChatMessage>,
): List<ChatMessage> {
    val shownIds = shown.mapTo(HashSet()) { it.id }
    val seen = HashSet<String>()
    val added = page.filter { it.id !in shownIds && seen.add(it.id) }
    return if (added.isEmpty()) shown else added + shown
}
