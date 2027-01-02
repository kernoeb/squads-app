package com.squads.app.ui.mail

import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import com.squads.app.R
import com.squads.app.data.MailAttachment
import com.squads.app.data.MailFolder
import com.squads.app.data.MailImportance
import com.squads.app.data.MailMessage
import com.squads.app.data.graphProfilePhotoUrl
import com.squads.app.data.toRelativeTime
import com.squads.app.ui.components.Avatar
import com.squads.app.ui.components.GlassHeaderScaffold
import com.squads.app.ui.components.ImportanceBadge
import com.squads.app.ui.components.KeepAtTopOnPrepend
import com.squads.app.ui.components.ListSkeleton
import com.squads.app.ui.components.ScreenHeader
import com.squads.app.ui.components.ScrollToTopOnTabReselect
import com.squads.app.ui.components.UnreadBadge
import com.squads.app.ui.components.rememberShowSkeleton
import com.squads.app.ui.navigation.MailList
import com.squads.app.ui.theme.BottomNavHeight
import com.squads.app.viewmodel.MailViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun MailScreen(
    viewModel: MailViewModel = hiltViewModel(),
    onMailClick: () -> Unit = {},
) {
    val messages by viewModel.messages.collectAsState()
    val folders by viewModel.folders.collectAsState()
    val currentFolderId by viewModel.currentFolderId.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val foldersLoading by viewModel.foldersLoading.collectAsState()
    val hasMore by viewModel.hasMore.collectAsState()
    val isLoadingMore by viewModel.isLoadingMore.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.statusMessage.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onAppResumed()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        MailListScreen(
            messages = messages,
            folders = folders,
            foldersLoading = foldersLoading,
            isLoading = isLoading || (foldersLoading && currentFolderId == null),
            hasMore = hasMore,
            isLoadingMore = isLoadingMore,
            currentFolderId = currentFolderId,
            onFolderClick = { viewModel.switchFolder(it) },
            onLoadMore = { viewModel.loadMoreMail() },
            onMailClick = { mail ->
                viewModel.selectMail(mail)
                onMailClick()
            },
        )
        val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = BottomNavHeight + systemNavInset + 8.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MailListScreen(
    messages: List<MailMessage>,
    folders: List<MailFolder>,
    foldersLoading: Boolean,
    isLoading: Boolean,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    currentFolderId: String?,
    onFolderClick: (String) -> Unit,
    onLoadMore: () -> Unit,
    onMailClick: (MailMessage) -> Unit,
) {
    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val listState = rememberLazyListState()
    ScrollToTopOnTabReselect(MailList, listState)
    val showSkeleton = rememberShowSkeleton(isEmpty = messages.isEmpty(), isLoading = isLoading)
    KeepAtTopOnPrepend(listState, messages.firstOrNull()?.id)
    var showFoldersSheet by remember { mutableStateOf(false) }

    val activeFolder =
        remember(folders, currentFolderId) {
            folders.firstOrNull { it.id == currentFolderId }
        }

    LaunchedEffect(listState, hasMore, isLoadingMore, isLoading) {
        if (!hasMore || isLoadingMore || isLoading) return@LaunchedEffect
        snapshotFlow {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible =
                listState.layoutInfo.visibleItemsInfo
                    .lastOrNull()
                    ?.index ?: 0
            total > 0 && lastVisible >= total - 5
        }.distinctUntilChanged()
            .filter { it }
            .collect { onLoadMore() }
    }

    GlassHeaderScaffold(
        scrolled = listState.canScrollBackward,
        header = {
            ScreenHeader(
                title = "Mail",
                actions = {
                    if (folders.isNotEmpty()) {
                        MailFolderSwitcherChip(
                            // The open folder can be missing, for example if it was deleted in Outlook.
                            label = activeFolder?.let(::formatFolderChipLabel) ?: "Folders",
                            onClick = { showFoldersSheet = true },
                        )
                    } else if (foldersLoading) {
                        Box(
                            modifier =
                                Modifier
                                    .width(96.dp)
                                    .height(28.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (showSkeleton) {
            ListSkeleton(PaddingValues(top = padding.calculateTopPadding()))
            return@GlassHeaderScaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = BottomNavHeight + systemNavInset),
        ) {
            items(messages, key = { it.id }, contentType = { "mail" }) { mail ->
                MailRow(mail = mail, onClick = { onMailClick(mail) })
                HorizontalDivider(
                    modifier = Modifier.padding(start = 76.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
            if (isLoadingMore) {
                item(contentType = "loadingMore") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }

    if (showFoldersSheet) {
        MailFoldersSheet(
            folders = folders,
            currentFolderId = currentFolderId,
            onFolderClick = { folderId ->
                showFoldersSheet = false
                onFolderClick(folderId)
            },
            onDismiss = { showFoldersSheet = false },
        )
    }
}

@Composable
private fun MailFolderSwitcherChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_folder),
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 170.dp),
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                painterResource(R.drawable.ic_chevron_down),
                contentDescription = "All folders",
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatFolderChipLabel(folder: MailFolder): String =
    if (folder.unreadItemCount > 0) {
        "${folder.displayName} (${folder.unreadItemCount})"
    } else {
        folder.displayName
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MailFoldersSheet(
    folders: List<MailFolder>,
    currentFolderId: String?,
    onFolderClick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val foldersWithChildren = remember(folders) { parentIdsWithChildren(folders) }
    var expandedIds by
        // Not keyed on the folders: a background refresh must not close what the user opened.
        remember(currentFolderId) {
            mutableStateOf(
                ancestorIds(folders, currentFolderId) + setOfNotNull(currentFolderId?.takeIf { it in foldersWithChildren }),
            )
        }
    val visibleRows = remember(folders, expandedIds) { visibleTreeRows(folders, expandedIds) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = "Folders",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
            ) {
                items(visibleRows, key = { it.id }) { folder ->
                    val isSelected = folder.id == currentFolderId
                    val hasChildren = folder.id in foldersWithChildren
                    val isExpanded = folder.id in expandedIds
                    val rowBg =
                        if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                        } else {
                            Color.Transparent
                        }
                    val contentColor =
                        if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .background(rowBg)
                                .clickable { onFolderClick(folder.id) }
                                .padding(
                                    start = (12 + folder.depth * 20).dp,
                                    end = 20.dp,
                                    top = 10.dp,
                                    bottom = 10.dp,
                                ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (hasChildren) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(28.dp)
                                        .clickable {
                                            expandedIds =
                                                if (isExpanded) {
                                                    expandedIds - folder.id
                                                } else {
                                                    expandedIds + folder.id
                                                }
                                        },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painterResource(
                                        if (isExpanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right,
                                    ),
                                    contentDescription = if (isExpanded) "Collapse folder" else "Expand folder",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Spacer(Modifier.width(28.dp))
                        }
                        Icon(
                            painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = if (isSelected) contentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = folder.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (folder.unreadItemCount > 0) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = folder.unreadItemCount.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MailRow(
    mail: MailMessage,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Avatar(name = mail.fromName, photoUrl = graphProfilePhotoUrl(mail.fromAddress))

        Spacer(Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = mail.fromName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (!mail.isRead) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mail.hasAttachments) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            painterResource(R.drawable.ic_paperclip),
                            contentDescription = null,
                            modifier = Modifier.height(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = mail.receivedDateTime.toRelativeTime(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                ImportanceBadge(mail.importance)
                if (mail.importance == MailImportance.HIGH) Spacer(Modifier.width(6.dp))
                Text(
                    text = mail.subject,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (!mail.isRead) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = mail.bodyPreview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!mail.isRead) {
                    Spacer(Modifier.width(8.dp))
                    UnreadBadge()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MailDetailScreen(
    mail: MailMessage,
    onBack: () -> Unit,
    statusMessages: Flow<String>,
    updatingRead: Boolean,
    needsDeleteConfirmation: suspend () -> Boolean?,
    onDelete: (Boolean) -> Unit,
    isBodyLoading: Boolean = false,
    httpClient: OkHttpClient? = null,
    authToken: String? = null,
    downloadingAttachmentId: String? = null,
    onToggleRead: () -> Unit = {},
    onArchive: () -> Unit = {},
    onAttachmentClick: (MailAttachment) -> Unit = {},
) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(statusMessages) { statusMessages.collect { snackbar.showSnackbar(it) } }
    val scope = rememberCoroutineScope()
    var checkingDelete by remember(mail.id) { mutableStateOf(false) }
    var confirmDelete by remember(mail.id) { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete permanently?") },
            text = { Text("This email will be permanently deleted. This can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete(true)
                }) { Text("Delete permanently") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(mail.subject, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_left), contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onToggleRead, enabled = !isBodyLoading && !updatingRead) {
                        Icon(
                            if (mail.isRead) painterResource(R.drawable.ic_mail) else painterResource(R.drawable.ic_mail_opened),
                            contentDescription = if (mail.isRead) "Mark as unread" else "Mark as read",
                        )
                    }
                    IconButton(onClick = onArchive) {
                        Icon(painterResource(R.drawable.ic_archive), contentDescription = "Archive")
                    }
                    IconButton(
                        enabled = !checkingDelete,
                        onClick = {
                            if (!checkingDelete) {
                                checkingDelete = true
                                scope.launch {
                                    when (needsDeleteConfirmation()) {
                                        true -> confirmDelete = true
                                        false -> onDelete(false)
                                        null -> Unit
                                    }
                                    checkingDelete = false
                                }
                            }
                        },
                    ) {
                        Icon(painterResource(R.drawable.ic_trash), contentDescription = "Delete")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp)) {
                Spacer(Modifier.height(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(name = mail.fromName, size = 40.dp, photoUrl = graphProfilePhotoUrl(mail.fromAddress))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(mail.fromName, fontWeight = FontWeight.SemiBold)
                        Text(
                            mail.fromAddress,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        mail.receivedDateTime.toRelativeTime(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (mail.attachments.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(mail.attachments, key = { it.id }) { att ->
                            val isDownloading = downloadingAttachmentId == att.id
                            AssistChip(
                                onClick = { onAttachmentClick(att) },
                                enabled = downloadingAttachmentId == null,
                                leadingIcon = {
                                    if (isDownloading) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(
                                            painterResource(R.drawable.ic_paperclip),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                },
                                label = {
                                    val sizeLabel = MailAttachmentHelper.formatSize(att.size)
                                    Text(
                                        if (sizeLabel.isNotEmpty()) "${att.name} ($sizeLabel)" else att.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                HorizontalDivider()
            }

            when {
                isBodyLoading && mail.body.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingIndicator()
                    }
                }
                mail.body.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "No content",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    // Keyed on the mail id so every mail, or the same one reopened, starts blocked.
                    var allowRemote by remember(mail.id) { mutableStateOf(false) }
                    // The scan shows the bar on the first frame. The WebView report only adds it
                    // later for a resource the scan missed.
                    val scanFoundRemote = remember(mail.body) { hasBlockableRemoteContent(mailBodyContent(mail.body)) }
                    var webViewBlockedRemote by remember(mail.id, mail.body) { mutableStateOf(false) }
                    if (!allowRemote && (scanFoundRemote || webViewBlockedRemote)) {
                        RemoteImagesBar(onShow = { allowRemote = true })
                    }
                    MailBodyWebView(
                        html = mail.body,
                        allowRemote = allowRemote,
                        onRemoteBlocked = { webViewBlockedRemote = true },
                        httpClient = httpClient,
                        authToken = authToken,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun MailBodyWebView(
    html: String,
    allowRemote: Boolean,
    onRemoteBlocked: () -> Unit,
    modifier: Modifier = Modifier,
    httpClient: OkHttpClient? = null,
    authToken: String? = null,
) {
    // The WebView client lives as long as the view and reads these from its own thread.
    val remoteAllowed = remember { AtomicBoolean(allowRemote) }
    val currentOnRemoteBlocked by rememberUpdatedState(onRemoteBlocked)
    val currentHttpClient by rememberUpdatedState(httpClient)
    val currentAuthToken by rememberUpdatedState(authToken)
    val textColor = MaterialTheme.colorScheme.onBackground
    val bgColor = MaterialTheme.colorScheme.background
    val linkColor = MaterialTheme.colorScheme.primary
    val textHex = remember(textColor) { textColor.toHex() }
    val bgHex = remember(bgColor) { bgColor.toHex() }
    val linkHex = remember(linkColor) { linkColor.toHex() }
    val bgArgb = remember(bgColor) { bgColor.toArgb() }

    val bodyContent = remember(html) { stripResourceHints(mailBodyContent(html)) }

    val styledHtml =
        remember(bodyContent, textHex, bgHex, linkHex) {
            """
            <html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <meta http-equiv="x-dns-prefetch-control" content="off">
            <style>
                body { color: $textHex !important; background: $bgHex !important; font-family: sans-serif; font-size: 15px; line-height: 1.5; padding: 16px; padding-bottom: 64px; margin: 0; word-wrap: break-word; }
                * { color: inherit !important; background-color: transparent !important; }
                a { color: $linkHex !important; }
                img { max-width: 100% !important; height: auto !important; }
                table { max-width: 100%; overflow-x: auto; }
                pre, code { white-space: pre-wrap; max-width: 100%; }
            </style>
            </head><body>$bodyContent</body></html>
            """.trimIndent()
        }

    // Android can crash when it draws a new WebView while the page slides, so it is built after the slide in
    // and hidden as soon as the page leaves.
    val navTransition = LocalNavAnimatedContentScope.current.transition
    val settled = navTransition.currentState == EnterExitState.Visible && navTransition.targetState == EnterExitState.Visible
    var built by remember { mutableStateOf(false) }
    if (settled) built = true
    if (!built) return

    AndroidView(
        factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(bgArgb)
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                webViewClient =
                    object : WebViewClient() {
                        override fun onPageFinished(
                            view: WebView?,
                            url: String?,
                        ) {
                            view?.clearHistory()
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            if (request == null) return true
                            val uri = request.url ?: return true
                            // Without a tap, the mail itself started it (a meta refresh, for example).
                            if (request.hasGesture()) openExternalLink(ctx, uri)
                            return true
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val url = request?.url?.toString() ?: return null
                            when (mailResourceAction(url, remoteAllowed.get())) {
                                MailResourceAction.ALLOW -> return null
                                MailResourceAction.BLOCK -> {
                                    view?.post { currentOnRemoteBlocked() }
                                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                                }
                                MailResourceAction.DENY -> {
                                    return WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
                                }
                                MailResourceAction.LOAD_WITH_GRAPH_TOKEN -> Unit
                            }
                            val client = currentHttpClient ?: return null
                            val token = currentAuthToken ?: return null
                            return try {
                                val okhttpRequest =
                                    okhttp3.Request
                                        .Builder()
                                        .url(url)
                                        .header("Authorization", "Bearer $token")
                                        .build()
                                val response = client.newCall(okhttpRequest).execute()
                                if (!response.isSuccessful) {
                                    response.close()
                                    return null
                                }
                                val contentType = response.header("Content-Type")?.substringBefore(";") ?: "image/png"
                                WebResourceResponse(contentType, "UTF-8", response.body.byteStream())
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                // The first load happens in update, which always runs after factory.
            }
        },
        update = { webView ->
            webView.visibility = if (settled) View.VISIBLE else View.INVISIBLE
            webView.setBackgroundColor(bgArgb)
            val loadKey = styledHtml to allowRemote
            if (webView.tag != loadKey) {
                webView.tag = loadKey
                remoteAllowed.set(allowRemote)
                webView.loadDataWithBaseURL(null, styledHtml, "text/html", "UTF-8", null)
            }
        },
        onRelease = { it.destroy() },
        modifier = modifier,
    )
}

@Composable
private fun RemoteImagesBar(onShow: () -> Unit) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "Images are hidden",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onShow) {
            Text("Show images")
        }
    }
    HorizontalDivider()
}

private fun Color.toHex(): String = String.format("#%06X", toArgb() and 0xFFFFFF)

private val BODY_TAG_REGEX = Regex("""<body[^>]*>([\s\S]*)</body>""", RegexOption.IGNORE_CASE)

// The WebView shows only what is inside <body>, so the <head> of the mail never loads.
private fun mailBodyContent(html: String): String =
    BODY_TAG_REGEX
        .find(html)
        ?.groupValues
        ?.get(1)
        ?.trim() ?: html
