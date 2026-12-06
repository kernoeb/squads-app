package com.squads.app.ui.mail

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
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
import okhttp3.OkHttpClient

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

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onAppResumed()
    }

    MailListScreen(
        messages = messages,
        folders = folders,
        foldersLoading = foldersLoading,
        isLoading = isLoading || foldersLoading,
        currentFolderId = currentFolderId,
        onFolderClick = { viewModel.switchFolder(it) },
        onMailClick = { mail ->
            viewModel.selectMail(mail)
            onMailClick()
        },
    )
}

@Composable
private fun MailListScreen(
    messages: List<MailMessage>,
    folders: List<MailFolder>,
    foldersLoading: Boolean,
    isLoading: Boolean,
    currentFolderId: String?,
    onFolderClick: (String) -> Unit,
    onMailClick: (MailMessage) -> Unit,
) {
    val systemNavInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val listState = rememberLazyListState()
    ScrollToTopOnTabReselect(MailList, listState)
    val showSkeleton = rememberShowSkeleton(isEmpty = messages.isEmpty(), isLoading = isLoading)
    KeepAtTopOnPrepend(listState, messages.firstOrNull()?.id)

    GlassHeaderScaffold(
        scrolled = listState.canScrollBackward,
        header = {
            ScreenHeader("Mail")
            // Keep the chip row while folders load and once any folder exists, so the header height stays the same.
            if (folders.isNotEmpty() || foldersLoading) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (folders.isEmpty()) {
                        item {
                            // The hidden chip gives the row the exact height of real chips.
                            Box(contentAlignment = Alignment.CenterStart) {
                                FilterChip(
                                    selected = false,
                                    onClick = {},
                                    enabled = false,
                                    label = { Text("Inbox") },
                                    modifier = Modifier.alpha(0f).clearAndSetSemantics {},
                                )
                                FolderChipsSkeleton()
                            }
                        }
                    }
                    items(folders, key = { it.id }) { folder ->
                        FilterChip(
                            selected = folder.id == currentFolderId,
                            onClick = { onFolderClick(folder.id) },
                            label = { Text(folder.displayName) },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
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
                            Icons.Default.AttachFile,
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
    isBodyLoading: Boolean = false,
    httpClient: OkHttpClient? = null,
    authToken: String? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(mail.subject, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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

                Spacer(Modifier.height(20.dp))
                HorizontalDivider()
            }

            when {
                isBodyLoading -> {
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
                    MailBodyWebView(
                        html = mail.body,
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
    modifier: Modifier = Modifier,
    httpClient: OkHttpClient? = null,
    authToken: String? = null,
) {
    val textColor = MaterialTheme.colorScheme.onBackground
    val bgColor = MaterialTheme.colorScheme.background
    val linkColor = MaterialTheme.colorScheme.primary
    val textHex = remember(textColor) { textColor.toHex() }
    val bgHex = remember(bgColor) { bgColor.toHex() }
    val linkHex = remember(linkColor) { linkColor.toHex() }
    val bgArgb = remember(bgColor) { bgColor.toArgb() }

    val bodyContent =
        remember(html) {
            BODY_TAG_REGEX
                .find(html)
                ?.groupValues
                ?.get(1)
                ?.trim() ?: html
        }

    val styledHtml =
        remember(bodyContent, textHex, bgHex, linkHex) {
            """
            <html><head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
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
                            val uri = request?.url ?: return true
                            openExternalLink(ctx, uri)
                            return true
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val url = request?.url?.toString() ?: return null
                            val client = httpClient ?: return null
                            val token = authToken ?: return null
                            // Only attach the Graph token to https://graph.microsoft.com (exact host).
                            if (!isGraphImageUrl(url)) return null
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
                loadDataWithBaseURL(null, styledHtml, "text/html", "UTF-8", null)
            }
        },
        update = { webView ->
            webView.setBackgroundColor(bgArgb)
            if (webView.tag != styledHtml) {
                webView.tag = styledHtml
                webView.loadDataWithBaseURL(null, styledHtml, "text/html", "UTF-8", null)
            }
        },
        onRelease = { it.destroy() },
        modifier = modifier,
    )
}

private fun Color.toHex(): String = String.format("#%06X", toArgb() and 0xFFFFFF)

private val BODY_TAG_REGEX = Regex("""<body[^>]*>([\s\S]*)</body>""", RegexOption.IGNORE_CASE)

// Grey chip shapes that hold the folder row's place while the folders load.
@Composable
private fun FolderChipsSkeleton(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(modifier) {
        listOf(64.dp, 92.dp, 72.dp, 108.dp).forEach { width ->
            Box(
                Modifier
                    .width(width)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(color),
            )
            Spacer(Modifier.width(8.dp))
        }
    }
}
