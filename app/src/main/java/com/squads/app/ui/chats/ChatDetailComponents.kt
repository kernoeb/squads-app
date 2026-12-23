package com.squads.app.ui.chats

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.text.Html
import android.text.method.LinkMovementMethod
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.squads.app.R
import com.squads.app.data.ChatMessage
import com.squads.app.data.ChatMessageComposer
import com.squads.app.data.ContentBlock
import com.squads.app.data.HtmlParser
import com.squads.app.data.QUICK_REACTIONS
import com.squads.app.data.toTimeString
import com.squads.app.data.trimKeepingIndent
import com.squads.app.ui.components.Avatar
import com.squads.app.ui.components.ReactionChip
import com.squads.app.ui.mail.openExternalLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
fun DateSeparator(date: LocalDate) {
    val today = LocalDate.now()
    val yesterday = today.minusDays(1)

    val label =
        when (date) {
            today -> "Today"
            yesterday -> "Yesterday"
            else -> date.format(DateTimeFormatter.ofPattern("EEEE, MMM d"))
        }

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun SwipeToReply(
    onReply: () -> Unit,
    content: @Composable () -> Unit,
) {
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thresholdPx = remember(density) { with(density) { 72.dp.toPx() } }
    val haptic = LocalHapticFeedback.current
    var pastThreshold by remember { mutableStateOf(false) }
    // The gesture outlives an edit of the message, and must quote the new text.
    val currentOnReply by rememberUpdatedState(onReply)

    Box(modifier = Modifier.fillMaxWidth()) {
        Icon(
            painterResource(R.drawable.ic_corner_up_left),
            contentDescription = null,
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 20.dp)
                    .size(24.dp)
                    .graphicsLayer {
                        val p = (-offsetX.value / thresholdPx).coerceIn(0f, 1f)
                        alpha = p
                        scaleX = 0.5f + 0.5f * p
                        scaleY = 0.5f + 0.5f * p
                    },
            tint =
                if (pastThreshold) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )

        Box(
            modifier =
                Modifier
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                    .pointerInput(Unit) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (pastThreshold) currentOnReply()
                                pastThreshold = false
                                scope.launch { offsetX.animateTo(0f) }
                            },
                            onDragCancel = {
                                pastThreshold = false
                                scope.launch { offsetX.animateTo(0f) }
                            },
                        ) { _, dragAmount ->
                            val maxDrag = -thresholdPx * 1.3f
                            val newValue =
                                (offsetX.value + dragAmount).coerceIn(maxDrag, 0f)
                            scope.launch { offsetX.snapTo(newValue) }
                            val nowPast = newValue <= -thresholdPx
                            if (nowPast && !pastThreshold) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            pastThreshold = nowPast
                        }
                    },
        ) {
            content()
        }
    }
}

@Composable
fun ReplyBanner(
    message: ChatMessage,
    onDismiss: () -> Unit,
    title: String? = null,
    dismissDescription: String = "Cancel reply",
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .width(3.dp)
                    .height(32.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title ?: if (message.isFromMe) "You" else message.senderName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                message.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
            Icon(
                painterResource(R.drawable.ic_x),
                contentDescription = dismissDescription,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun MessageRow(
    msg: ChatMessage,
    senderPhotoUrl: String? = null,
    isFirstInGroup: Boolean = true,
    isLastRead: Boolean = false,
    onImageClick: (String) -> Unit = {},
    onLongClick: (() -> Unit)? = null,
    onReactionClick: ((String) -> Unit)? = null,
) {
    val textColor = MaterialTheme.colorScheme.onSurface
    val textColorArgb = remember(textColor) { textColor.toArgb() }
    val linkColor = MaterialTheme.colorScheme.primary
    val linkColorArgb = remember(linkColor) { linkColor.toArgb() }
    val quoteBarColorArgb = MaterialTheme.colorScheme.outlineVariant.toArgb()
    val codeBackgroundArgb = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
    val density = LocalDensity.current
    val subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)

    val context = LocalContext.current
    val rowPress = remember { MutableInteractionSource() }
    val textPress = remember { TextPress(rowPress) }
    val scope = rememberCoroutineScope()
    val longPress by rememberUpdatedState(onLongClick ?: { copyMessageText(context, msg) })

    Box {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .onPlaced { textPress.row = it }
                    .combinedClickable(
                        interactionSource = rowPress,
                        indication = LocalIndication.current,
                        onClick = {},
                        onLongClick = { longPress() },
                    ).padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = messageRowTopPadding(isFirstInGroup),
                        bottom = MESSAGE_ROW_BOTTOM_PADDING,
                    ),
        ) {
            Box(modifier = Modifier.width(40.dp)) {
                if (isFirstInGroup) {
                    Avatar(
                        name = msg.senderName,
                        size = 32.dp,
                        photoUrl = senderPhotoUrl,
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                if (isFirstInGroup) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (msg.isFromMe) "You" else msg.senderName,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color =
                                if (msg.isFromMe) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                        )
                        Text(
                            msg.timestamp.toTimeString() + if (msg.isEdited) " · Edited" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = subtitleColor,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                }

                if (msg.replyToName != null) {
                    Row(
                        modifier =
                            Modifier
                                .padding(bottom = 4.dp)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .width(3.dp)
                                    .height(28.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                msg.replyToName,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (!msg.replyToPreview.isNullOrBlank()) {
                                Text(
                                    msg.replyToPreview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }

                val contentBlocks =
                    remember(msg.id, msg.contentHtml, msg.content, msg.imageUrls) {
                        val parsed = HtmlParser.messageBlocks(msg.contentHtml, msg.content, msg.imageUrls)
                        buildList {
                            addAll(parsed)
                            // Only the local demo picker can supply a content URI. Remote HTML stays HTTPS-only.
                            if (msg.isFromMe && msg.id.startsWith("local-")) {
                                msg.imageUrls.filter { it.startsWith("content://") }.forEach { add(ContentBlock.Image(it)) }
                            }
                        }
                    }

                contentBlocks.forEach { block ->
                    when (block) {
                        is ContentBlock.Image -> MessageImage(block, onImageClick)
                        is ContentBlock.Text -> {
                            val linkedText =
                                remember(block.html, quoteBarColorArgb) {
                                    Html
                                        .fromHtml(block.html, Html.FROM_HTML_MODE_COMPACT)
                                        .withSafeLinks()
                                        .withListMarkers(markerWidthPx = with(density) { 22.dp.roundToPx() })
                                        .withParagraphGaps(gapPx = with(density) { 6.dp.roundToPx() })
                                        .withQuoteBars(
                                            color = quoteBarColorArgb,
                                            barWidthPx = with(density) { 3.dp.toPx() },
                                            gapPx = with(density) { 10.dp.roundToPx() },
                                        ).trimKeepingIndent()
                                        // After the trim, which would remove the padding of code at either end.
                                        .withInlineCode()
                                }
                            var textCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                            AndroidView(
                                modifier = Modifier.contentFrame(block.frame).onPlaced { textCoordinates = it },
                                factory = { ctx ->
                                    MessageTextView(ctx).apply {
                                        setTextColor(textColorArgb)
                                        setLinkTextColor(linkColorArgb)
                                        textSize = 15f
                                        // Close to the line height of Teams, which reads less cramped.
                                        setLineSpacing(0f, 1.15f)
                                        movementMethod = LinkMovementMethod.getInstance()
                                        // The TextView takes the touches for its links, so the row never sees this press.
                                        var longPressed = false
                                        setOnLongClickListener {
                                            longPressed = true
                                            longPress()
                                            true
                                        }
                                        // Without this, lifting the finger after a long press on a link opens it too.
                                        setOnTouchListener { _, event ->
                                            textPress.onTouch(event, textCoordinates, scope)
                                            if (event.actionMasked == MotionEvent.ACTION_DOWN) longPressed = false
                                            if (event.actionMasked == MotionEvent.ACTION_UP && longPressed) {
                                                event.action = MotionEvent.ACTION_CANCEL
                                            }
                                            false
                                        }
                                    }
                                },
                                update = { textView ->
                                    textView.text = linkedText
                                    textView.setTextColor(textColorArgb)
                                    textView.setLinkTextColor(linkColorArgb)
                                    textView.setCodeColors(background = codeBackgroundArgb, outline = quoteBarColorArgb)
                                },
                            )
                        }
                    }
                }

                val files = remember(msg.fileNoticesHtml) { ChatMessageComposer.sharedFiles(msg.fileNoticesHtml) }
                files.forEach { file ->
                    FileChip(
                        file = file,
                        onClick = { file.url?.let { openExternalLink(context, Uri.parse(it)) } },
                        onLongClick = { longPress() },
                    )
                }

                // Only the first message of a group has a header to show it in.
                if (msg.isEdited && !isFirstInGroup) {
                    Text(
                        "Edited",
                        modifier = Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = subtitleColor,
                    )
                }

                // Reactions
                if (msg.reactions.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        msg.reactions.forEach { reaction ->
                            ReactionChip(
                                reaction.emoji,
                                reaction.count,
                                imageUrl = reaction.imageUrl,
                                selected = reaction.mine,
                                // A reaction cached before keys were stored has none to send.
                                onClick =
                                    onReactionClick
                                        ?.takeIf { reaction.key.isNotEmpty() }
                                        ?.let { click -> { click(reaction.key) } },
                            )
                        }
                    }
                }
            }
        }
        // In the row's side padding, so it moves no text when it appears.
        if (isLastRead) {
            Icon(
                painterResource(R.drawable.ic_eye),
                contentDescription = "Read",
                modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 4.dp).size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Shows the row's press highlight when the finger is on its text: the TextView takes those touches for its links. */
private class TextPress(
    private val interactions: MutableInteractionSource,
) {
    var row: LayoutCoordinates? = null
    private var pending: Job? = null
    private var press: PressInteraction.Press? = null

    fun onTouch(
        event: MotionEvent,
        text: LayoutCoordinates?,
        scope: CoroutineScope,
    ) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val row = row?.takeIf { it.isAttached } ?: return
                if (text?.isAttached != true) return
                val position = row.localPositionOf(text, Offset(event.x, event.y))
                pending?.cancel()
                pending =
                    scope.launch {
                        // Same wait as Compose, so a scroll does not flash the row.
                        delay(ViewConfiguration.getTapTimeout().toLong())
                        press = PressInteraction.Press(position).also { interactions.tryEmit(it) }
                    }
            }
            MotionEvent.ACTION_UP -> end { PressInteraction.Release(it) }
            MotionEvent.ACTION_CANCEL -> end { PressInteraction.Cancel(it) }
        }
    }

    private fun end(interaction: (PressInteraction.Press) -> PressInteraction) {
        pending?.cancel()
        press?.let { interactions.tryEmit(interaction(it)) }
        press = null
    }
}

@Composable
private fun Modifier.contentFrame(frame: ContentBlock.Frame): Modifier {
    if (frame == ContentBlock.Frame.NONE) return this
    val shape = MaterialTheme.shapes.extraSmall
    val isCode = frame == ContentBlock.Frame.CODE
    return padding(vertical = 4.dp)
        .then(if (isCode) Modifier.fillMaxWidth() else Modifier)
        .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
        .padding(horizontal = if (isCode) 12.dp else 8.dp, vertical = 8.dp)
}

private val IMAGE_MAX_WIDTH = 350.dp

@Composable
private fun MessageImage(
    block: ContentBlock.Image,
    onImageClick: (String) -> Unit,
) {
    var loading by remember(block.url) { mutableStateOf(true) }
    val width = block.width
    val height = block.height
    // The skeleton only holds the room while the image loads. The image keeps sizing itself from
    // the loaded file, in pixels, so its final size does not depend on the size in the HTML.
    Box {
        if (loading && width != null && height != null) {
            ImageSkeleton(
                Modifier
                    .widthIn(max = IMAGE_MAX_WIDTH)
                    .width(with(LocalDensity.current) { width.toDp() })
                    .padding(vertical = 4.dp)
                    .aspectRatio(width.toFloat() / height)
                    .clip(MaterialTheme.shapes.small),
            )
        }
        AsyncImage(
            model = block.url,
            contentDescription = "Image",
            modifier =
                Modifier
                    .widthIn(max = IMAGE_MAX_WIDTH)
                    .padding(vertical = 4.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable { onImageClick(block.url) },
            contentScale = ContentScale.FillWidth,
            onSuccess = { loading = false },
            onError = { loading = false },
        )
    }
}

// Same pulse as the chat skeleton. The alpha is read in the layer, so only this box redraws.
@Composable
private fun ImageSkeleton(modifier: Modifier) {
    val pulse by rememberInfiniteTransition(label = "imageSkeleton").animateFloat(
        initialValue = 0.5f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(durationMillis = 900, easing = LinearEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    Box(modifier.graphicsLayer { alpha = pulse }.background(color))
}

internal val MESSAGE_ROW_BOTTOM_PADDING = 1.dp

internal fun messageRowTopPadding(isFirstInGroup: Boolean) = if (isFirstInGroup) 10.dp else 1.dp

fun copyMessageText(
    context: Context,
    msg: ChatMessage,
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("message", msg.content))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageActionsSheet(
    message: ChatMessage,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                QUICK_REACTIONS.forEach { (key, emoji) ->
                    val mine = message.reactions.any { it.key == key && it.mine }
                    val colors = MaterialTheme.colorScheme
                    Box(
                        modifier =
                            Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(if (mine) colors.primaryContainer else colors.surfaceContainerHigh)
                                .clickable { onReact(key) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emoji, fontSize = 22.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            ListItem(
                headlineContent = { Text("Reply") },
                leadingContent = { Icon(painterResource(R.drawable.ic_corner_up_left), contentDescription = null) },
                modifier = Modifier.clickable(onClick = onReply),
            )
            ListItem(
                headlineContent = { Text("Copy text") },
                leadingContent = { Icon(painterResource(R.drawable.ic_copy), contentDescription = null) },
                modifier = Modifier.clickable(onClick = onCopy),
            )
            if (onEdit != null) {
                ListItem(
                    headlineContent = { Text("Edit") },
                    leadingContent = { Icon(painterResource(R.drawable.ic_pencil), contentDescription = null) },
                    modifier = Modifier.clickable(onClick = onEdit),
                )
            }
            if (onDelete != null) {
                ListItem(
                    headlineContent = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    leadingContent = {
                        Icon(painterResource(R.drawable.ic_trash), contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    },
                    modifier = Modifier.clickable(onClick = onDelete),
                )
            }
        }
    }
}
