package com.squads.app.ui.chats

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import coil3.compose.AsyncImage
import com.squads.app.R
import com.squads.app.data.ChatMessage
import com.squads.app.data.NOTES_CHAT_ID
import com.squads.app.data.PresenceAvailability
import com.squads.app.data.graphProfilePhotoUrl
import com.squads.app.data.lastReadMessageId
import com.squads.app.ui.components.ChatAvatar
import com.squads.app.ui.components.EmptyScreen
import com.squads.app.ui.components.GlassBackdrop
import com.squads.app.ui.components.animateScrollToCenter
import com.squads.app.ui.components.animateScrollToStart
import com.squads.app.viewmodel.ChatsViewModel
import com.squads.app.viewmodel.canDelete
import com.squads.app.viewmodel.canEdit
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.materials.CupertinoMaterials
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Duration

private const val MESSAGE_GROUP_GAP_MINUTES = 5L
private const val JUMP_HIGHLIGHT_MS = 3_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatDetailScreen(
    viewModel: ChatsViewModel,
    onBack: () -> Unit,
    jumpToFoundMessage: Boolean = false,
) {
    val chat by viewModel.selectedChat.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val messagesLoading by viewModel.messagesLoading.collectAsState()
    val presenceMap by viewModel.presenceMap.collectAsState()
    val typingSenders by viewModel.typingSenders.collectAsState()
    val loadingOlder by viewModel.loadingOlder.collectAsState()
    val hasOlder by viewModel.hasOlder.collectAsState()
    val uploadingChatIds by viewModel.uploadingChatIds.collectAsState()
    val isUploadingImage = chat?.id in uploadingChatIds
    var inputText by remember { mutableStateOf("") }
    var pendingImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val imagePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxItems = 4)) { uris ->
            if (uris.isNotEmpty()) {
                pendingImages = (pendingImages + uris).distinct().take(4)
            }
        }
    var fullscreenImageUrl by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val hazeState = remember { HazeState() }
    val scope = rememberCoroutineScope()
    var replyingTo by remember { mutableStateOf<ChatMessage?>(null) }
    var lastReplyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    if (replyingTo != null) lastReplyTarget = replyingTo
    var actionTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var editing by remember { mutableStateOf<ChatMessage?>(null) }
    var lastEditTarget by remember { mutableStateOf<ChatMessage?>(null) }
    if (editing != null) lastEditTarget = editing
    // What was typed before an edit started, given back when the edit ends.
    var draftBeforeEdit by remember { mutableStateOf("") }
    val stopEditing = {
        if (editing != null) {
            editing = null
            inputText = draftBeforeEdit
            draftBeforeEdit = ""
        }
    }
    var deleteTarget by remember { mutableStateOf<ChatMessage?>(null) }
    val context = LocalContext.current

    // Restore only in the original chat, without replacing a newer draft or an edit.
    val failedUploads by viewModel.failedUploads.collectAsState()
    val chatId = chat?.id
    val composerEmpty = editing == null && inputText.isEmpty() && pendingImages.isEmpty() && replyingTo == null
    LaunchedEffect(chatId, failedUploads[chatId], composerEmpty) {
        if (chatId == null || !composerEmpty) return@LaunchedEffect
        val draft = viewModel.takeFailedUpload(chatId) ?: return@LaunchedEffect
        inputText = draft.text
        pendingImages = draft.images
        replyingTo = draft.replyTo
    }

    LaunchedEffect(viewModel) {
        viewModel.actionError.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    }

    val showScrollToBottom by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 3 }
    }

    val reversedMessages = remember(messages) { messages.reversed() }
    val readUpTo by viewModel.readUpTo.collectAsState()
    val lastReadId = remember(messages, readUpTo) { lastReadMessageId(messages, readUpTo) }
    val itemIndexes = remember(reversedMessages) { messageItemIndexes(reversedMessages) }
    val search = rememberChatSearch(viewModel, messages)

    // Keyed on the newest message: older pages arrive at the top and must not move the list.
    LaunchedEffect(messages.lastOrNull()?.id) {
        // While searching, the list stays on the match.
        if (!search.isOpen && messages.isNotEmpty() && listState.firstVisibleItemIndex <= 3) {
            listState.animateScrollToItem(0)
        }
    }

    // Keyed on the row count, not on loadingOlder: that state can end before the new rows are laid out, and
    // would load a page too many. Each load adds or removes rows, so a list still near its top asks again.
    LaunchedEffect(listState, viewModel) {
        snapshotFlow {
            val layout = listState.layoutInfo
            val near = isNearOldest(layout.visibleItemsInfo.lastOrNull()?.index, layout.totalItemsCount)
            layout.totalItemsCount.takeIf { near && hasOlder && !messagesLoading }
        }.distinctUntilChanged()
            .filterNotNull()
            .collect { viewModel.loadOlderMessages() }
    }

    // Building the first rows during the open transition makes it stutter,
    // so the messages wait until the page has finished sliding in.
    val navTransition = LocalNavAnimatedContentScope.current.transition
    val entered by remember { derivedStateOf { navTransition.currentState == EnterExitState.Visible } }

    val currentChat = chat

    val currentItemIndexes by rememberUpdatedState(itemIndexes)
    LaunchedEffect(search.currentMatchId, entered) {
        val index = search.currentMatchId?.let { currentItemIndexes[it] } ?: return@LaunchedEffect
        if (entered) listState.animateScrollToCenter(index)
    }

    // A message opened from the Search tab: scroll to it once its page is loaded, then tint it for a moment.
    val foundMessageId by viewModel.foundMessageId.collectAsState()
    var jumpPending by rememberSaveable { mutableStateOf(jumpToFoundMessage) }
    var jumpHighlightId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(search.isOpen) { if (search.isOpen) jumpPending = false }
    // Once the user scrolls, a message that is found late must not pull the list away.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions
            .filterIsInstance<DragInteraction.Start>()
            .first()
        jumpPending = false
    }
    // Waits for the server page: it replaces the cached page, and the message may not be in it.
    LaunchedEffect(jumpPending, foundMessageId, entered, itemIndexes, messagesLoading) {
        if (!jumpPending) return@LaunchedEffect
        val id = foundMessageId ?: return@LaunchedEffect
        val index = itemIndexes[id] ?: return@LaunchedEffect
        if (!entered || messagesLoading) return@LaunchedEffect
        listState.animateScrollToCenter(index)
        jumpHighlightId = id
        jumpPending = false
    }
    LaunchedEffect(jumpHighlightId) {
        if (jumpHighlightId != null) {
            delay(JUMP_HIGHLIGHT_MS)
            jumpHighlightId = null
        }
    }

    Scaffold(
        topBar = {
            // Always on: a chat opens on its newest messages, so older ones almost always sit under the bar.
            // Thick, so photos that load under the bar do not flash through it.
            Box {
                GlassBackdrop(
                    hazeState,
                    visible = true,
                    modifier = Modifier.matchParentSize(),
                    style = CupertinoMaterials.thick(),
                )
                TopAppBar(
                    colors =
                        TopAppBarDefaults.topAppBarColors(
                            containerColor = Color.Transparent,
                            scrolledContainerColor = Color.Transparent,
                        ),
                    title = {
                        if (search.isOpen) {
                            ChatSearchField(search)
                        } else if (currentChat != null) {
                            val isNotes = currentChat.id == NOTES_CHAT_ID
                            // Notes is your own chat: your presence there is noise, and two sources disagree on it.
                            val memberPresence =
                                if (currentChat.isOneOnOne && !isNotes) {
                                    currentChat.memberId?.let { presenceMap[it] }
                                } else {
                                    null
                                }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ChatAvatar(
                                    chat = currentChat,
                                    size = 36.dp,
                                    presence = memberPresence,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(
                                        currentChat.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    // Teams rarely sends the name: in a 1:1 the person is
                                    // obvious, in a group they are not.
                                    val typingLabel =
                                        typingSenders[currentChat.id]?.let { sender ->
                                            when {
                                                sender.isNotEmpty() -> "$sender is typing…"
                                                currentChat.isOneOnOne -> "Typing…"
                                                else -> "Someone is typing…"
                                            }
                                        }
                                    val subtitle =
                                        typingLabel
                                            ?: if (isNotes) {
                                                "Only you"
                                            } else if (currentChat.isOneOnOne) {
                                                memberPresence?.takeIf { it != PresenceAvailability.Unknown }?.displayName
                                            } else {
                                                "${currentChat.memberCount} members"
                                            }
                                    if (subtitle != null) {
                                        Text(
                                            subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = if (search.isOpen) search::close else onBack) {
                            Icon(
                                painterResource(R.drawable.ic_arrow_left),
                                contentDescription = if (search.isOpen) "Close search" else "Back",
                            )
                        }
                    },
                    actions = {
                        if (search.isOpen) {
                            ChatSearchActions(search)
                        } else {
                            if (currentChat != null && currentChat.isOneOnOne && currentChat.id != NOTES_CHAT_ID) {
                                currentChat.memberId?.takeIf { it.isNotBlank() }?.let {
                                    com.squads.app.CallButtons(it, currentChat.title, currentChat.id)
                                }
                            }
                            IconButton(onClick = search::open) {
                                Icon(painterResource(R.drawable.ic_search), contentDescription = "Search in chat")
                            }
                        }
                    },
                )
            }
        },
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.ime),
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(bottom = innerPadding.calculateBottomPadding())
                    .imePadding()
                    .hazeSource(state = hazeState),
        ) {
            val showMessages = entered && messages.isNotEmpty()
            if (entered && !messagesLoading && messages.isEmpty()) {
                EmptyScreen(
                    title = "No messages yet",
                    subtitle = "Start the conversation!",
                    modifier = Modifier.weight(1f).padding(top = innerPadding.calculateTopPadding()),
                )
            } else {
                Box(modifier = Modifier.weight(1f)) {
                    if (showMessages) {
                        val matchHighlight = MaterialTheme.colorScheme.primaryContainer

                        // Fade the messages in: appearing at once, they changed the glass bar's tone in one step.
                        val listAlpha = remember { Animatable(0f) }
                        LaunchedEffect(Unit) { listAlpha.animateTo(1f, tween(durationMillis = 250)) }
                        Box(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = listAlpha.value }) {
                            LazyColumn(
                                modifier =
                                    Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp),
                                state = listState,
                                reverseLayout = true,
                                contentPadding = PaddingValues(top = innerPadding.calculateTopPadding()),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                item { Spacer(Modifier.height(16.dp)) }

                                reversedMessages.forEachIndexed { index, msg ->
                                    val prevMsg = reversedMessages.getOrNull(index + 1)
                                    val msgDate = msg.timestamp.toLocalDate()
                                    val prevMsgDate = prevMsg?.timestamp?.toLocalDate()

                                    val sameSender =
                                        if (msg.isFromMe || prevMsg?.isFromMe == true) {
                                            msg.isFromMe == prevMsg?.isFromMe
                                        } else {
                                            msg.senderId == prevMsg?.senderId
                                        }
                                    val tooFarApart =
                                        prevMsg != null &&
                                            Duration.between(msg.timestamp, prevMsg.timestamp).abs().toMinutes() >=
                                            MESSAGE_GROUP_GAP_MINUTES
                                    val isFirstInGroup =
                                        prevMsg == null || !sameSender || prevMsgDate != msgDate || tooFarApart

                                    item(key = msg.id, contentType = "message") {
                                        val highlight =
                                            when (msg.id) {
                                                search.currentMatchId, jumpHighlightId -> matchHighlight
                                                in search.matchIds -> matchHighlight.copy(alpha = 0.35f)
                                                else -> null
                                            }
                                        Box(
                                            modifier =
                                                if (highlight != null) {
                                                    Modifier.matchTint(highlight, isFirstInGroup)
                                                } else {
                                                    Modifier
                                                },
                                        ) {
                                            SwipeToReply(onReply = { replyingTo = msg }) {
                                                MessageRow(
                                                    msg = msg,
                                                    senderPhotoUrl = graphProfilePhotoUrl(msg.senderObjectId),
                                                    isFirstInGroup = isFirstInGroup,
                                                    isLastRead = msg.id == lastReadId,
                                                    onImageClick = { url -> fullscreenImageUrl = url },
                                                    onLongClick = { actionTarget = msg },
                                                    onReactionClick = { key ->
                                                        viewModel.toggleReaction(currentChat?.id ?: "", msg, key)
                                                    },
                                                )
                                            }
                                        }
                                    }

                                    if (prevMsgDate != msgDate) {
                                        item(key = "date-$msgDate", contentType = "dateSeparator") {
                                            DateSeparator(msgDate)
                                        }
                                    }
                                }

                                item { Spacer(Modifier.height(8.dp)) }

                                // Last in a reversed list, so it sits above the oldest message. Rows added
                                // here do not move the ones on screen: the list keeps its place from the bottom.
                                if (loadingOlder || !hasOlder) {
                                    item(key = "older-header", contentType = "olderHeader") {
                                        OlderMessagesHeader(loading = loadingOlder)
                                    }
                                }
                            }

                            androidx.compose.animation.AnimatedVisibility(
                                visible = showScrollToBottom,
                                modifier =
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(16.dp),
                                enter = fadeIn() + scaleIn(),
                                exit = fadeOut() + scaleOut(),
                            ) {
                                SmallFloatingActionButton(
                                    onClick = { scope.launch { listState.animateScrollToStart() } },
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    elevation =
                                        FloatingActionButtonDefaults.elevation(
                                            defaultElevation = 3.dp,
                                        ),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_chevron_down),
                                        contentDescription = "Scroll to bottom",
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                    // Rows are costly to build, so they wait for the slide to end. A skeleton is cheap,
                    // and stands in for them meanwhile, and on a first opening while the server answers.
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !showMessages,
                        enter = fadeIn(),
                        exit = fadeOut(tween(durationMillis = 250)),
                    ) {
                        ChatSkeleton(Modifier.padding(top = innerPadding.calculateTopPadding()))
                    }
                }
            }

            AnimatedVisibility(
                visible = editing != null,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            ) {
                lastEditTarget?.let { msg ->
                    ReplyBanner(
                        message = msg,
                        onDismiss = stopEditing,
                        title = "Editing message",
                        dismissDescription = "Cancel editing",
                    )
                }
            }

            AnimatedVisibility(
                visible = replyingTo != null && editing == null,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            ) {
                lastReplyTarget?.let { msg ->
                    ReplyBanner(
                        message = msg,
                        onDismiss = { replyingTo = null },
                    )
                }
            }

            if (!composerEmpty && failedUploads[chatId] != null) {
                Text(
                    "Your unsent photo message will return when the input is empty.",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            if (pendingImages.isNotEmpty() && editing == null) {
                PendingImageStrip(
                    uris = pendingImages,
                    enabled = !isUploadingImage,
                    onRemove = { uri -> pendingImages = pendingImages.filterNot { it == uri } },
                )
            }

            MessageInput(
                value = inputText,
                onValueChange = { inputText = it },
                onPickImage =
                    if (editing == null && !isUploadingImage && failedUploads[chatId] == null) {
                        {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        }
                    } else {
                        null
                    },
                onSend = {
                    val target = editing
                    if (target != null) {
                        viewModel.editMessage(chat?.id ?: "", target, inputText)
                        stopEditing()
                    } else if (pendingImages.isNotEmpty()) {
                        val imagesToSend = pendingImages
                        val textToSend = inputText
                        val replyTarget = replyingTo
                        viewModel.sendMessageWithImages(
                            context = context,
                            chatId = chat?.id ?: "",
                            content = textToSend,
                            imageUris = imagesToSend,
                            replyTo = replyTarget,
                            onQueued = {
                                inputText = ""
                                pendingImages = emptyList()
                                replyingTo = null
                            },
                        )
                    } else if (inputText.isNotBlank()) {
                        viewModel.sendMessage(chat?.id ?: "", inputText, replyingTo)
                        inputText = ""
                        replyingTo = null
                    }
                },
                hazeState = hazeState,
                isEditing = editing != null,
                canSend = (inputText.isNotBlank() || pendingImages.isNotEmpty()) && !isUploadingImage,
                isUploading = isUploadingImage,
            )
        }
    }

    actionTarget?.let { msg ->
        val chatId = chat?.id ?: ""
        MessageActionsSheet(
            message = msg,
            onReact = { key ->
                viewModel.toggleReaction(chatId, msg, key)
                actionTarget = null
            },
            onReply = {
                stopEditing()
                replyingTo = msg
                actionTarget = null
            },
            onCopy = {
                copyMessageText(context, msg)
                actionTarget = null
            },
            onEdit =
                if (msg.canEdit()) {
                    {
                        replyingTo = null
                        if (editing == null) draftBeforeEdit = inputText
                        editing = msg
                        inputText = msg.content
                        actionTarget = null
                    }
                } else {
                    null
                },
            onDelete =
                if (msg.canDelete()) {
                    {
                        deleteTarget = msg
                        actionTarget = null
                    }
                } else {
                    null
                },
            onDismiss = { actionTarget = null },
        )
    }

    deleteTarget?.let { msg ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete this message?") },
            text = { Text("Everyone in the chat loses it. You cannot undo this.") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteMessage(chat?.id ?: "", msg)
                    if (editing?.id == msg.id) stopEditing()
                    deleteTarget = null
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            },
        )
    }

    // Fullscreen image viewer
    if (fullscreenImageUrl != null) {
        ImageViewer(
            imageUrl = fullscreenImageUrl!!,
            onDismiss = { fullscreenImageUrl = null },
        )
    }
}

@Composable
private fun PendingImageStrip(
    uris: List<Uri>,
    enabled: Boolean,
    onRemove: (Uri) -> Unit,
) {
    LazyRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(uris, key = { it.toString() }) { uri ->
            Box(modifier = Modifier.size(64.dp)) {
                AsyncImage(
                    model = uri,
                    contentDescription = "Selected image",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.small),
                )
                if (enabled) {
                    IconButton(
                        onClick = { onRemove(uri) },
                        modifier =
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.65f)),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_x),
                            contentDescription = "Remove image",
                            tint = Color.White,
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageInput(
    value: String,
    onValueChange: (String) -> Unit,
    onPickImage: (() -> Unit)?,
    onSend: () -> Unit,
    hazeState: HazeState,
    isEditing: Boolean = false,
    canSend: Boolean = value.isNotBlank(),
    isUploading: Boolean = false,
) {
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    // Text set from outside, such as a message to edit, puts the cursor at its end.
    if (field.text != value) field = TextFieldValue(value, TextRange(value.length))
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(isEditing) { if (isEditing) focusRequester.requestFocus() }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .hazeBlur(input = HazeInput.Backdrop(hazeState), style = CupertinoMaterials.regular())
                .padding(8.dp)
                .clip(MaterialTheme.shapes.large)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        // The buttons stay at the bottom while a long message grows.
        verticalAlignment = Alignment.Bottom,
    ) {
        TextField(
            value = field,
            onValueChange = {
                field = it
                onValueChange(it.text)
            },
            modifier = Modifier.weight(1f).focusRequester(focusRequester),
            placeholder = {
                Text(
                    "Type a message",
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                )
            },
            colors =
                TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.None),
            keyboardActions = KeyboardActions.Default,
        )
        if (onPickImage != null) {
            IconButton(onClick = onPickImage, modifier = Modifier.padding(vertical = 4.dp)) {
                Icon(
                    painterResource(R.drawable.ic_photo),
                    contentDescription = "Attach image",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FloatingActionButton(
            modifier = Modifier.padding(6.dp).size(44.dp),
            onClick = { if (canSend) onSend() },
            containerColor =
                if (canSend) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
            contentColor =
                if (canSend) {
                    MaterialTheme.colorScheme.onPrimary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
            shape = MaterialTheme.shapes.medium,
            elevation =
                FloatingActionButtonDefaults.elevation(
                    defaultElevation = 0.dp,
                    pressedElevation = 0.dp,
                ),
        ) {
            if (isUploading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    if (isEditing) painterResource(R.drawable.ic_check) else painterResource(R.drawable.ic_send),
                    contentDescription = if (isEditing) "Save" else "Send",
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
}

// The row has more space above than below, so the tint is drawn with the same margin on both
// sides of the content. Drawing it, instead of padding the row, keeps the list from moving.
private fun Modifier.matchTint(
    color: Color,
    isFirstInGroup: Boolean,
) = drawBehind {
    val top = (messageRowTopPadding(isFirstInGroup) - MATCH_TINT_MARGIN).toPx()
    val bottom = size.height + (MATCH_TINT_MARGIN - MESSAGE_ROW_BOTTOM_PADDING).toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(0f, top),
        size = Size(size.width, bottom - top),
        cornerRadius = CornerRadius(12.dp.toPx()),
    )
}

private val MATCH_TINT_MARGIN = 6.dp
