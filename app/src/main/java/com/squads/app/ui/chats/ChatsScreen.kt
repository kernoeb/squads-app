package com.squads.app.ui.chats

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.squads.app.data.ChatConversation
import com.squads.app.data.NOTES_CHAT_ID
import com.squads.app.data.PresenceAvailability
import com.squads.app.data.toRelativeTime
import com.squads.app.ui.components.ChatAvatar
import com.squads.app.ui.components.GlassHeaderScaffold
import com.squads.app.ui.components.KeepAtTopOnPrepend
import com.squads.app.ui.components.ListSkeleton
import com.squads.app.ui.components.ScreenHeader
import com.squads.app.ui.components.ScrollToTopOnTabReselect
import com.squads.app.ui.components.TenantSwitcherChip
import com.squads.app.ui.components.UnreadBadge
import com.squads.app.ui.components.rememberShowSkeleton
import com.squads.app.ui.navigation.ChatsList
import com.squads.app.ui.theme.BottomNavHeight
import com.squads.app.viewmodel.ChatsViewModel

@Composable
fun ChatsScreen(
    viewModel: ChatsViewModel = hiltViewModel(),
    activeTenantName: String? = null,
    hasMultipleTenants: Boolean = false,
    onOpenTenantSwitcher: () -> Unit = {},
    onChatClick: (ChatConversation) -> Unit = {},
    onProfileClick: () -> Unit = {},
) {
    val chats by viewModel.chats.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val presenceMap by viewModel.presenceMap.collectAsState()

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onAppResumed()
    }

    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val listState = rememberLazyListState()
    ScrollToTopOnTabReselect(ChatsList, listState)
    KeepAtTopOnPrepend(listState, chats.firstOrNull()?.id)
    val showSkeleton = rememberShowSkeleton(isEmpty = chats.isEmpty(), isLoading = isLoading)

    GlassHeaderScaffold(
        scrolled = listState.canScrollBackward,
        header = {
            ScreenHeader("Chats") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasMultipleTenants && !activeTenantName.isNullOrBlank()) {
                        TenantSwitcherChip(
                            tenantName = activeTenantName,
                            onClick = onOpenTenantSwitcher,
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    // The 48dp touch area pads the icon by 12dp: shift it so the icon lines up with the title margin.
                    IconButton(onClick = onProfileClick, modifier = Modifier.offset(x = 12.dp)) {
                        Icon(
                            Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    ) { padding ->
        if (showSkeleton) {
            ListSkeleton(PaddingValues(top = padding.calculateTopPadding()), lines = 2)
            return@GlassHeaderScaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = BottomNavHeight + systemNavInset),
        ) {
            items(chats, key = { it.id }, contentType = { "chat" }) { chat ->
                ChatRow(
                    chat = chat,
                    presence = if (chat.isOneOnOne && chat.id != NOTES_CHAT_ID) chat.memberId?.let { presenceMap[it] } else null,
                    onClick = {
                        viewModel.selectChat(chat)
                        onChatClick(chat)
                    },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 76.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
        }
    }
}

@Composable
private fun ChatRow(
    chat: ChatConversation,
    presence: PresenceAvailability? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChatAvatar(chat = chat, presence = presence)

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = chat.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (chat.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = chat.lastMessageTime.toRelativeTime(),
                    style = MaterialTheme.typography.bodySmall,
                    color =
                        if (chat.isUnread) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }

            Spacer(Modifier.height(2.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = chat.lastMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (chat.isUnread) {
                    Spacer(Modifier.width(8.dp))
                    UnreadBadge()
                }
            }
        }
    }
}
