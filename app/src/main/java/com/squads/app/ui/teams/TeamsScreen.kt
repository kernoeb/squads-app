package com.squads.app.ui.teams

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.squads.app.data.Channel
import com.squads.app.data.ChannelMessage
import com.squads.app.data.Team
import com.squads.app.data.graphGroupPhotoUrl
import com.squads.app.data.graphProfilePhotoUrl
import com.squads.app.data.toRelativeTime
import com.squads.app.ui.chats.ChatSkeleton
import com.squads.app.ui.components.Avatar
import com.squads.app.ui.components.EmptyScreen
import com.squads.app.ui.components.GlassHeaderScaffold
import com.squads.app.ui.components.ListSkeleton
import com.squads.app.ui.components.ReactionChip
import com.squads.app.ui.components.ScreenHeader
import com.squads.app.ui.components.ScrollToTopOnTabReselect
import com.squads.app.ui.components.animateScrollToCenter
import com.squads.app.ui.components.rememberShowSkeleton
import com.squads.app.ui.theme.BottomNavHeight
import com.squads.app.viewmodel.TeamsViewModel
import dev.chrisbanes.haze.blur.materials.CupertinoMaterials
import com.squads.app.ui.navigation.Teams as TeamsRoute

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamsScreen(viewModel: TeamsViewModel = hiltViewModel()) {
    val teams by viewModel.teams.collectAsState()
    val selectedTeam by viewModel.selectedTeam.collectAsState()
    val channelMessages by viewModel.channelMessages.collectAsState()
    val selectedChannelName by viewModel.selectedChannelName.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val channelLoading by viewModel.channelLoading.collectAsState()
    val channelFailed by viewModel.channelFailed.collectAsState()

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onAppResumed()
    }

    BackHandler(enabled = selectedTeam != null) {
        viewModel.goBack()
    }

    // The header and list below compose apart from this function, so they must not read selectedTeam again.
    val team = selectedTeam
    when {
        selectedChannelName != null -> {
            val channelKey = selectedChannelName.orEmpty()
            val search = rememberChannelSearch(channelKey, channelMessages)
            val expandedThreads = remember(channelKey) { mutableStateListOf<String>() }
            // A match in a reply is only visible once its thread is open.
            LaunchedEffect(search.currentMatch) {
                val match = search.currentMatch ?: return@LaunchedEffect
                if (match.isReply && match.threadId !in expandedThreads) expandedThreads += match.threadId
            }
            // Opens on the newest messages, so older ones almost always sit under the bar: the glass stays on.
            GlassHeaderScaffold(
                header = { BackBar("# $selectedChannelName", onBack = { viewModel.goBack() }, search = search) },
                scrolled = true,
                style = CupertinoMaterials.thick(),
            ) { padding ->
                val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val placeholderPadding =
                    Modifier.padding(top = padding.calculateTopPadding(), bottom = BottomNavHeight + systemNavInset)
                when {
                    channelMessages.isNotEmpty() ->
                        ChannelMessagesView(
                            messages = channelMessages,
                            topPadding = padding.calculateTopPadding(),
                            expandedThreads = expandedThreads,
                            search = search,
                        )
                    channelFailed ->
                        EmptyScreen(
                            title = "Couldn't load messages",
                            subtitle = "Check your connection, then open the channel again.",
                            modifier = placeholderPadding,
                        )
                    channelLoading -> ChatSkeleton(placeholderPadding)
                    else ->
                        EmptyScreen(
                            title = "No messages yet",
                            subtitle = "Messages posted in this channel will show here.",
                            modifier = placeholderPadding,
                        )
                }
            }
        }
        team != null -> {
            val channelsState = rememberLazyListState()
            GlassHeaderScaffold(
                header = { BackBar(team.displayName, onBack = { viewModel.goBack() }) },
                scrolled = channelsState.canScrollBackward,
            ) { padding ->
                ChannelsListView(
                    team = team,
                    listState = channelsState,
                    topPadding = padding.calculateTopPadding(),
                    onChannelClick = { channel ->
                        viewModel.selectChannel(team.id, channel.id, channel.displayName)
                    },
                )
            }
        }
        else -> {
            TeamsListView(teams = teams, isLoading = isLoading, onTeamClick = { viewModel.selectTeam(it) })
        }
    }
}

/**
 * A back arrow and a title, drawn transparent so the glass header shows through.
 * With [search], a search button opens a search field in place of the title.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackBar(
    title: String,
    onBack: () -> Unit,
    search: ChannelSearchState? = null,
) {
    val searching = search?.isOpen == true
    TopAppBar(
        title = {
            if (searching) {
                ChannelSearchField(search)
            } else {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            IconButton(onClick = if (searching) search::close else onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = if (searching) "Close search" else "Back",
                )
            }
        },
        actions = {
            if (search == null) return@TopAppBar
            if (searching) {
                ChannelSearchActions(search)
            } else {
                IconButton(onClick = search::open) {
                    Icon(Icons.Default.Search, contentDescription = "Search in channel")
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
        // The glass header already leaves room for the status bar.
        windowInsets = WindowInsets(0),
    )
}

@Composable
private fun TeamsListView(
    teams: List<Team>,
    isLoading: Boolean,
    onTeamClick: (Team) -> Unit,
) {
    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val listState = rememberLazyListState()
    ScrollToTopOnTabReselect(TeamsRoute, listState)
    val showSkeleton = rememberShowSkeleton(isEmpty = teams.isEmpty(), isLoading = isLoading)

    GlassHeaderScaffold(
        scrolled = listState.canScrollBackward,
        header = { ScreenHeader("Teams") },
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
            items(teams, key = { it.id }, contentType = { "team" }) { team ->
                Card(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clickable { onTeamClick(team) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(name = team.displayName, size = 48.dp, isGroup = true, photoUrl = graphGroupPhotoUrl(team.groupId))
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(
                                team.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "${team.channels.size} channels",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelsListView(
    team: Team,
    listState: LazyListState,
    topPadding: Dp,
    onChannelClick: (Channel) -> Unit,
) {
    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    // The bottom bar floats over the list: without this padding the last channels hide under it.
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topPadding, bottom = BottomNavHeight + systemNavInset),
    ) {
        items(team.channels, key = { it.id }, contentType = { "channel" }) { channel ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { onChannelClick(channel) }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.Tag,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                Text(channel.displayName, style = MaterialTheme.typography.bodyLarge)
            }
            HorizontalDivider(
                modifier = Modifier.padding(start = 52.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelMessagesView(
    messages: List<ChannelMessage>,
    topPadding: Dp,
    expandedThreads: SnapshotStateList<String>,
    search: ChannelSearchState,
) {
    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()
    val currentMessages by rememberUpdatedState(messages)
    // A thread taller than the screen shows its start, so a match lower in it can still be off screen.
    var revealId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(search.currentMatch) {
        val match = search.currentMatch ?: return@LaunchedEffect
        val index = currentMessages.indexOfFirst { it.id == match.threadId }
        if (index >= 0) listState.animateScrollToCenter(index)
        revealId = match.messageId
    }

    val matchHighlight = MaterialTheme.colorScheme.primaryContainer
    val surface = MaterialTheme.colorScheme.surface
    val matchIds = remember(search.matches) { search.matches.mapTo(HashSet()) { it.messageId } }
    val currentId = search.currentMatch?.messageId

    fun highlightOf(id: String): Color? =
        when (id) {
            currentId -> matchHighlight
            in matchIds -> matchHighlight.copy(alpha = 0.35f).compositeOver(surface)
            else -> null
        }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        contentPadding = PaddingValues(top = topPadding + 8.dp, bottom = BottomNavHeight + systemNavInset + 16.dp),
    ) {
        items(messages, key = { it.id }, contentType = { "channelMessage" }) { msg ->
            val repliesExpanded = msg.id in expandedThreads
            val rootRequester = rememberRevealRequester(revealId == msg.id) { revealId = null }

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = highlightOf(msg.id) ?: surface),
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Column(modifier = Modifier.bringIntoViewRequester(rootRequester)) {
                        if (msg.subject.isNotEmpty()) {
                            Text(
                                msg.subject,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(6.dp))
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(
                                name = msg.senderName,
                                size = 32.dp,
                                isBot = msg.isBot,
                                photoUrl = msg.senderPhotoUrl ?: graphProfilePhotoUrl(msg.senderObjectId),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(msg.senderName, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                msg.timestamp.toRelativeTime(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(msg.content, style = MaterialTheme.typography.bodyMedium)
                    }

                    if (msg.reactions.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            msg.reactions.forEach { r -> ReactionChip(r.emoji, r.count, imageUrl = r.imageUrl) }
                        }
                    }

                    if (msg.replyCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier =
                                Modifier
                                    .clickable { if (repliesExpanded) expandedThreads -= msg.id else expandedThreads += msg.id }
                                    .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Reply,
                                contentDescription = null,
                                modifier = Modifier.height(14.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (repliesExpanded) {
                                    "Hide replies"
                                } else {
                                    "${msg.replyCount} ${if (msg.replyCount == 1) "reply" else "replies"}"
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                        }

                        AnimatedVisibility(
                            visible = repliesExpanded,
                            enter = expandVertically(),
                            exit = shrinkVertically(),
                        ) {
                            Column {
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                                msg.replies.forEach { reply ->
                                    ReplyRow(
                                        reply,
                                        highlight = highlightOf(reply.id),
                                        reveal = revealId == reply.id,
                                        onRevealed = { revealId = null },
                                    )
                                    Spacer(Modifier.height(8.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReplyRow(
    reply: ChannelMessage,
    highlight: Color? = null,
    reveal: Boolean = false,
    onRevealed: () -> Unit = {},
) {
    val requester = rememberRevealRequester(reveal, onRevealed)
    val tint =
        if (highlight != null) {
            Modifier.clip(RoundedCornerShape(8.dp)).background(highlight)
        } else {
            Modifier
        }
    Row(
        modifier =
            Modifier
                .bringIntoViewRequester(requester)
                .fillMaxWidth()
                .then(tint)
                .padding(start = 8.dp, top = 2.dp, bottom = 2.dp),
    ) {
        Avatar(
            name = reply.senderName,
            size = 24.dp,
            isBot = reply.isBot,
            photoUrl = reply.senderPhotoUrl ?: graphProfilePhotoUrl(reply.senderObjectId),
        )
        Spacer(Modifier.width(8.dp))
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(reply.senderName, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(6.dp))
                Text(
                    reply.timestamp.toRelativeTime(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(reply.content, style = MaterialTheme.typography.bodySmall)
            if (reply.reactions.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    reply.reactions.forEach { r -> ReactionChip(r.emoji, r.count, imageUrl = r.imageUrl) }
                }
            }
        }
    }
}

// Scrolls the requester's content into view once each time [reveal] turns true.
@Composable
private fun rememberRevealRequester(
    reveal: Boolean,
    onRevealed: () -> Unit,
): BringIntoViewRequester {
    val requester = remember { BringIntoViewRequester() }
    val done by rememberUpdatedState(onRevealed)
    LaunchedEffect(reveal) {
        if (reveal) {
            requester.bringIntoView()
            done()
        }
    }
    return requester
}
