package com.squads.app.ui.search

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.squads.app.data.SearchResult
import com.squads.app.data.SearchResultType
import com.squads.app.data.toRelativeTime
import com.squads.app.ui.components.GlassHeaderScaffold
import com.squads.app.ui.components.LoadingScreen
import com.squads.app.ui.components.ScreenHeader
import com.squads.app.ui.components.ScrollToTopOnTabReselect
import com.squads.app.ui.theme.BottomNavHeight
import com.squads.app.viewmodel.SearchViewModel
import com.squads.app.ui.navigation.Search as SearchRoute

@Composable
fun SearchScreen(
    viewModel: SearchViewModel = hiltViewModel(),
    onChatClick: (chatId: String) -> Unit = {},
    onMessageClick: (chatId: String, messageId: String?, sentAt: Long?) -> Unit = { _, _, _ -> },
    onMailClick: (mailId: String) -> Unit = {},
) {
    val query by viewModel.query.collectAsState()
    val results by viewModel.results.collectAsState()
    val isSearching by viewModel.isSearching.collectAsState()

    val listState = rememberLazyListState()
    ScrollToTopOnTabReselect(SearchRoute, listState)
    LaunchedEffect(query) { listState.scrollToItem(0) }

    GlassHeaderScaffold(
        scrolled = listState.canScrollBackward,
        header = {
            ScreenHeader("Search")

            OutlinedTextField(
                value = query,
                onValueChange = { viewModel.search(it) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                placeholder = { Text("Search chats, messages and mail") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                shape = MaterialTheme.shapes.large,
                colors =
                    OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    ),
                singleLine = true,
            )

            Spacer(Modifier.height(12.dp))
        },
    ) { padding ->
        val topPadding = padding.calculateTopPadding()
        if (query.isBlank()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(top = topPadding).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(48.dp))
                Icon(
                    Icons.Default.Search,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.outlineVariant,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    "Search across all your conversations,\nemails, and events",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (isSearching && results.isEmpty()) {
            LoadingScreen(Modifier.padding(top = topPadding))
        } else if (results.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(top = topPadding).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(48.dp))
                Text(
                    "No results for \"$query\"",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = topPadding, bottom = BottomNavHeight + systemNavInset),
            ) {
                results.groupBy { it.type }.forEach { (type, section) ->
                    item(key = "header-$type", contentType = "header") { SectionHeader(sectionTitle(type)) }
                    items(section, key = { "${it.type}-${it.chatId}-${it.id}-${it.sentAtMillis}" }, contentType = { it.type }) { result ->
                        SearchResultRow(
                            result = result,
                            onClick =
                                when (result.type) {
                                    SearchResultType.CHAT -> ({ onChatClick(result.id) })
                                    SearchResultType.MESSAGE -> (
                                        {
                                            onMessageClick(
                                                result.chatId,
                                                result.id.ifEmpty { null },
                                                result.sentAtMillis,
                                            )
                                        }
                                    )
                                    SearchResultType.MAIL -> ({ onMailClick(result.id) })
                                    SearchResultType.CALENDAR -> null
                                },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 56.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                }
            }
        }
    }
}

private fun sectionTitle(type: SearchResultType): String =
    when (type) {
        SearchResultType.CHAT -> "Chats"
        SearchResultType.MESSAGE -> "Messages"
        SearchResultType.MAIL -> "Mail"
        SearchResultType.CALENDAR -> "Events"
    }

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

// The words that matched in bold, the rest as plain text.
private fun highlighted(
    text: String,
    ranges: List<IntRange>,
): AnnotatedString =
    buildAnnotatedString {
        append(text)
        ranges
            .filter { it.first >= 0 && it.last < text.length }
            .forEach { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
    }

@Composable
private fun SearchResultRow(
    result: SearchResult,
    onClick: (() -> Unit)?,
) {
    val icon =
        when (result.type) {
            SearchResultType.CHAT -> Icons.AutoMirrored.Filled.Chat
            SearchResultType.MESSAGE -> Icons.Default.ChatBubbleOutline
            SearchResultType.MAIL -> Icons.Default.Email
            SearchResultType.CALENDAR -> Icons.Default.CalendarMonth
        }
    val typeLabel =
        when (result.type) {
            SearchResultType.CHAT -> "Chat"
            SearchResultType.MESSAGE -> "Message"
            SearchResultType.MAIL -> "Mail"
            SearchResultType.CALENDAR -> "Event"
        }
    // A message shows when it was sent: the section header already says what it is.
    val label = result.timestamp?.toRelativeTime() ?: typeLabel

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            icon,
            contentDescription = typeLabel,
            modifier = Modifier.size(24.dp).padding(top = 2.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    result.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                result.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val isMessage = result.type == SearchResultType.MESSAGE
            Text(
                highlighted(result.preview, result.previewHighlights),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isMessage) 0.9f else 0.7f),
                maxLines = if (isMessage) 2 else 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
