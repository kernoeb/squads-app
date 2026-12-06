package com.squads.app.ui.chats

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// How many rows from the top of the chat list the next older page starts to load.
internal const val OLDER_PAGE_THRESHOLD = 5

private const val INDICATOR_DELAY_MS = 300L

// The list is reversed, so the oldest messages are its last rows.
internal fun isNearOldest(
    lastVisibleIndex: Int?,
    totalItems: Int,
    threshold: Int = OLDER_PAGE_THRESHOLD,
): Boolean = lastVisibleIndex != null && totalItems > 0 && lastVisibleIndex >= totalItems - 1 - threshold

@Composable
fun OlderMessagesHeader(loading: Boolean) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            // Most pages arrive quickly: shown at once, the spinner would only flash.
            var showIndicator by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                delay(INDICATOR_DELAY_MS)
                showIndicator = true
            }
            if (showIndicator) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp).semantics { contentDescription = "Loading older messages" },
                    strokeWidth = 2.dp,
                )
            }
        } else {
            Text(
                text = "Start of conversation",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
