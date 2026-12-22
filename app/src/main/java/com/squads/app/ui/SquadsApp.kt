package com.squads.app.ui

import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.ShortNavigationBarItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import com.squads.app.ui.auth.LoginScreen
import com.squads.app.ui.calendar.CalendarScreen
import com.squads.app.ui.chats.ChatDetailScreen
import com.squads.app.ui.chats.ChatsScreen
import com.squads.app.ui.components.EmptyScreen
import com.squads.app.ui.components.LoadingScreen
import com.squads.app.ui.components.LocalIsOnline
import com.squads.app.ui.components.LocalTabReselects
import com.squads.app.ui.components.TenantSwitcherSheet
import com.squads.app.ui.mail.MailDetailScreen
import com.squads.app.ui.mail.MailScreen
import com.squads.app.ui.navigation.ChatDetail
import com.squads.app.ui.navigation.ChatsList
import com.squads.app.ui.navigation.MailDetail
import com.squads.app.ui.navigation.MailList
import com.squads.app.ui.navigation.Navigator
import com.squads.app.ui.navigation.Profile
import com.squads.app.ui.navigation.parentMetadata
import com.squads.app.ui.navigation.rememberNavigationState
import com.squads.app.ui.profile.ProfileScreen
import com.squads.app.ui.search.SearchScreen
import com.squads.app.ui.teams.TeamsScreen
import com.squads.app.viewmodel.AuthViewModel
import com.squads.app.viewmodel.ChatsViewModel
import com.squads.app.viewmodel.MailViewModel
import com.squads.app.viewmodel.MessageTarget
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.materials.CupertinoMaterials
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.flow.MutableSharedFlow
import com.squads.app.ui.navigation.Calendar as CalendarRoute
import com.squads.app.ui.navigation.Search as SearchRoute
import com.squads.app.ui.navigation.Teams as TeamsRoute

// Detail pages slide in, mirroring the back slide. The chat builds its messages only once
// the slide ends, so it uses a tween, which ends on time.
private val slideInFromRight =
    NavDisplay.transitionSpec {
        slideInHorizontally(tween(DETAIL_SLIDE_MS)) { it } togetherWith
            slideOutHorizontally(tween(DETAIL_SLIDE_MS)) { -it }
    }

private const val DETAIL_SLIDE_MS = 300

private data class BottomNavItem(
    val route: NavKey,
    val label: String,
    val icon: ImageVector,
)

private val bottomNavItems =
    listOf(
        BottomNavItem(ChatsList, "Chats", Icons.AutoMirrored.Filled.Chat),
        BottomNavItem(MailList, "Mail", Icons.Default.Email),
        BottomNavItem(CalendarRoute, "Calendar", Icons.Default.CalendarMonth),
        BottomNavItem(TeamsRoute, "Teams", Icons.Default.Groups),
        BottomNavItem(SearchRoute, "Search", Icons.Default.Search),
    )

private val topLevelRoutes: Set<NavKey> = setOf(ChatsList, MailList, CalendarRoute, TeamsRoute, SearchRoute)

private const val CHATS_CONTENT_KEY = "chats"
private const val MAIL_CONTENT_KEY = "mail"

@Composable
fun SquadsApp(
    authViewModel: AuthViewModel = hiltViewModel(),
    pendingChatId: String? = null,
    onPendingChatConsumed: () -> Unit = {},
) {
    val isAuthenticated by authViewModel.isAuthenticated.collectAsState()
    val deviceCodeState by authViewModel.deviceCodeState.collectAsState()
    val isLoggingOut by authViewModel.isLoggingOut.collectAsState()
    val isSwitchingTenant by authViewModel.isSwitchingTenant.collectAsState()
    val tenantSwitchVersion by authViewModel.tenantSwitchVersion.collectAsState()
    val tenantError by authViewModel.tenantError.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(tenantError) {
        val err = tenantError ?: return@LaunchedEffect
        android.widget.Toast
            .makeText(context, err, android.widget.Toast.LENGTH_LONG)
            .show()
        authViewModel.clearTenantError()
    }

    // The window behind is always light, so these pages need their own background in dark mode.
    if (isLoggingOut || isSwitchingTenant) {
        Surface(modifier = Modifier.fillMaxSize()) { LoadingScreen() }
    } else if (!isAuthenticated) {
        Surface(modifier = Modifier.fillMaxSize()) {
            LoginScreen(
                deviceCodeState = deviceCodeState,
                onRequestCode = { authViewModel.requestCode() },
                onOpenBrowser = { activity -> authViewModel.openBrowserAndPoll(activity) },
                onMockLogin = { authViewModel.mockLogin() },
                onReset = { authViewModel.resetState() },
            )
        }
    } else {
        key(tenantSwitchVersion) {
            MainApp(
                authViewModel = authViewModel,
                pendingChatId = pendingChatId,
                onPendingChatConsumed = onPendingChatConsumed,
            )
        }
    }
}

@Composable
private fun MainApp(
    authViewModel: AuthViewModel,
    pendingChatId: String? = null,
    onPendingChatConsumed: () -> Unit = {},
) {
    val navigationState =
        rememberNavigationState(
            startRoute = ChatsList,
            topLevelRoutes = topLevelRoutes,
        )
    val navigator = remember { Navigator(navigationState) }
    val tenants by authViewModel.tenants.collectAsState()
    val activeTenantId by authViewModel.activeTenantId.collectAsState()
    val homeTenantId by authViewModel.homeTenantId.collectAsState()
    val activeTenantName by authViewModel.activeTenantName.collectAsState()
    var showTenantSwitcher by remember { mutableStateOf(false) }

    LaunchedEffect(pendingChatId) {
        if (!pendingChatId.isNullOrBlank()) {
            navigator.openInTab(ChatsList, ChatDetail(chatId = pendingChatId))
            onPendingChatConsumed()
        }
    }
    val view = LocalView.current
    val hazeState = remember { HazeState() }
    val isOnline by authViewModel.isOnline.collectAsState()
    val tabReselects = remember { MutableSharedFlow<NavKey>(extraBufferCapacity = 1) }

    val showBottomBar by remember {
        derivedStateOf {
            val key = navigationState.backStacks[navigationState.topLevelRoute]?.lastOrNull()
            key in topLevelRoutes
        }
    }

    @Suppress("UnusedMaterial3ScaffoldPaddingParameter")
    CompositionLocalProvider(LocalIsOnline provides isOnline, LocalTabReselects provides tabReselects) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            bottomBar = {
                if (showBottomBar) {
                    val hazeStyle = CupertinoMaterials.regular()
                    ShortNavigationBar(
                        containerColor = Color.Transparent,
                        modifier =
                            Modifier.hazeBlur(
                                input = HazeInput.Backdrop(hazeState),
                                style = hazeStyle,
                            ),
                    ) {
                        bottomNavItems.forEach { item ->
                            ShortNavigationBarItem(
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label) },
                                selected = item.route == navigationState.topLevelRoute,
                                onClick = {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    if (item.route == navigationState.topLevelRoute) {
                                        tabReselects.tryEmit(item.route)
                                    } else {
                                        navigator.navigate(item.route)
                                    }
                                },
                                colors =
                                    ShortNavigationBarItemDefaults.colors(
                                        selectedIndicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                    ),
                            )
                        }
                    }
                }
            },
        ) { _ ->
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .hazeSource(state = hazeState),
            ) {
                val provider =
                    entryProvider {
                        entry<ChatsList>(
                            clazzContentKey = { CHATS_CONTENT_KEY },
                        ) {
                            val chatsViewModel: ChatsViewModel = hiltViewModel()
                            ChatsScreen(
                                viewModel = chatsViewModel,
                                activeTenantName = activeTenantName,
                                hasMultipleTenants = tenants.size > 1,
                                onOpenTenantSwitcher = { showTenantSwitcher = true },
                                onChatClick = { chat ->
                                    navigator.navigate(ChatDetail(chatId = chat.id))
                                },
                                onProfileClick = {
                                    navigator.navigate(Profile)
                                },
                            )
                        }

                        entry<ChatDetail>(
                            metadata = parentMetadata(CHATS_CONTENT_KEY) + slideInFromRight,
                        ) { route ->
                            Surface(modifier = Modifier.fillMaxSize()) {
                                val chatsViewModel: ChatsViewModel = hiltViewModel()
                                // A system back gesture skips onBack: stop polling when the page leaves instead.
                                // A rotation also disposes the page, so polling starts again when it comes back.
                                val target =
                                    if (route.messageId != null || route.sentAt != null) {
                                        MessageTarget(route.messageId, route.sentAt)
                                    } else {
                                        null
                                    }
                                DisposableEffect(route.chatId, target) {
                                    // Search and a restored page only know the chat id.
                                    chatsViewModel.openChat(route.chatId)
                                    target?.let { chatsViewModel.findMessage(route.chatId, it) }
                                    chatsViewModel.resumeMessagePolling(route.chatId)
                                    onDispose {
                                        chatsViewModel.stopMessagePolling(route.chatId)
                                        target?.let { chatsViewModel.stopFindingMessage(route.chatId, it) }
                                    }
                                }
                                ChatDetailScreen(
                                    viewModel = chatsViewModel,
                                    jumpToFoundMessage = target != null,
                                    onBack = {
                                        chatsViewModel.stopMessagePolling()
                                        navigator.goBack()
                                    },
                                )
                            }
                        }

                        entry<MailList>(
                            clazzContentKey = { MAIL_CONTENT_KEY },
                        ) {
                            val mailViewModel: MailViewModel = hiltViewModel()
                            MailScreen(
                                viewModel = mailViewModel,
                                onMailClick = {
                                    navigator.navigate(MailDetail(mailId = "selected"))
                                },
                            )
                        }

                        entry<MailDetail>(
                            metadata = parentMetadata(MAIL_CONTENT_KEY) + slideInFromRight,
                        ) { route ->
                            val mailViewModel: MailViewModel = hiltViewModel()
                            val context = LocalContext.current
                            if (route.fromSearch) {
                                LaunchedEffect(route.mailId) { mailViewModel.openMail(route.mailId) }
                            }
                            val goBack = {
                                navigator.goBack()
                                mailViewModel.clearSelection()
                            }
                            BackHandler(onBack = goBack)
                            Surface(modifier = Modifier.fillMaxSize()) {
                                val selectedMail by mailViewModel.selectedMail.collectAsState()
                                val isDetailLoading by mailViewModel.isDetailLoading.collectAsState()
                                val authToken by mailViewModel.authToken.collectAsState()
                                val openMailFailed by mailViewModel.openMailFailed.collectAsState()
                                val downloadingAttachmentId by mailViewModel.downloadingAttachmentId.collectAsState()
                                val readUpdates by mailViewModel.readUpdates.collectAsState()
                                if (openMailFailed) {
                                    EmptyScreen(title = "Could not open this email", subtitle = "Check your connection and try again")
                                } else if (selectedMail != null) {
                                    val mail = selectedMail!!
                                    MailDetailScreen(
                                        statusMessages = mailViewModel.statusMessage,
                                        updatingRead = mail.id in readUpdates,
                                        mail = mail,
                                        onBack = goBack,
                                        isBodyLoading = isDetailLoading,
                                        httpClient = mailViewModel.okHttpClient,
                                        authToken = authToken,
                                        downloadingAttachmentId = downloadingAttachmentId,
                                        onToggleRead = { mailViewModel.toggleRead(mail) },
                                        onArchive = { mailViewModel.moveMail(mail, archive = true, goBack = goBack) },
                                        needsDeleteConfirmation = { mailViewModel.needsDeleteConfirmation(mail) },
                                        onDelete = { confirmed ->
                                            mailViewModel.moveMail(
                                                mail,
                                                archive = false,
                                                permanentDeleteConfirmed = confirmed,
                                                goBack = goBack,
                                            )
                                        },
                                        onAttachmentClick = { att ->
                                            mailViewModel.downloadAndOpenAttachment(context, mail.id, att)
                                        },
                                    )
                                } else {
                                    LoadingScreen()
                                }
                            }
                        }

                        entry<CalendarRoute> { CalendarScreen() }
                        entry<TeamsRoute> { TeamsScreen() }
                        entry<SearchRoute> {
                            SearchScreen(
                                onChatClick = { chatId ->
                                    navigator.openFromSearch(ChatsList, ChatDetail(chatId = chatId, fromSearch = true))
                                },
                                onMessageClick = { chatId, messageId, sentAt ->
                                    navigator.openFromSearch(
                                        ChatsList,
                                        ChatDetail(chatId = chatId, fromSearch = true, messageId = messageId, sentAt = sentAt),
                                    )
                                },
                                onMailClick = { mailId ->
                                    navigator.openFromSearch(MailList, MailDetail(mailId = mailId, fromSearch = true))
                                },
                            )
                        }

                        entry<Profile>(metadata = slideInFromRight) {
                            Surface(modifier = Modifier.fillMaxSize()) {
                                ProfileScreen(
                                    authViewModel = authViewModel,
                                    onBack = { navigator.goBack() },
                                )
                            }
                        }
                    }

                NavDisplay(
                    entries = navigationState.toDecoratedEntries(provider),
                    onBack = { navigator.goBack() },
                    // Tabs switch at once, as in most apps. Detail pages bring their own slide.
                    transitionSpec = { EnterTransition.None togetherWith ExitTransition.None },
                    popTransitionSpec = {
                        slideInHorizontally(initialOffsetX = { -it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { it })
                    },
                    predictivePopTransitionSpec = { _ ->
                        slideInHorizontally(initialOffsetX = { -it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { it })
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (showTenantSwitcher && tenants.isNotEmpty()) {
            TenantSwitcherSheet(
                tenants = tenants,
                activeTenantId = activeTenantId,
                homeTenantId = homeTenantId,
                onSelect = { tenant -> authViewModel.switchTenant(tenant) },
                onDismiss = { showTenantSwitcher = false },
            )
        }
    }
}
