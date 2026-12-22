package com.squads.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.squads.app.auth.AuthManager
import com.squads.app.data.TrouterClient
import com.squads.app.data.calendar.CalendarSyncScheduler
import com.squads.app.data.push.ChatNotifier
import com.squads.app.data.push.PushSettings
import com.squads.app.data.push.TrouterPushService
import com.squads.app.ui.SquadsApp
import com.squads.app.ui.theme.SquadsTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var calendarSync: CalendarSyncScheduler

    @Inject lateinit var authManager: AuthManager

    @Inject lateinit var pushSettings: PushSettings

    @Inject lateinit var trouterClient: TrouterClient

    @Inject lateinit var chatNotifier: ChatNotifier

    private val pendingChatId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            extractPendingChatId(intent)
        }

        setContent {
            val openChatId by pendingChatId.collectAsState()
            SquadsTheme {
                SquadsApp(
                    pendingChatId = openChatId,
                    onPendingChatConsumed = { pendingChatId.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractPendingChatId(intent)
    }

    override fun onStart() {
        super.onStart()
        chatNotifier.isAppInForeground = true
        chatNotifier.activeChatId?.let { chatNotifier.cancelForChat(it) }
        trouterClient.setBackgroundMode(false)
        calendarSync.onAppStart()
        if (pushSettings.enabled.value && authManager.isAuthenticated.value && !authManager.isDemoMode) {
            TrouterPushService.start(this)
        }
    }

    override fun onStop() {
        super.onStop()
        chatNotifier.isAppInForeground = false
        trouterClient.setBackgroundMode(true)
    }

    private fun extractPendingChatId(intent: Intent?) {
        val chatId = intent?.getStringExtra(ChatNotifier.EXTRA_OPEN_CHAT_ID)
        if (!chatId.isNullOrBlank()) {
            pendingChatId.value = chatId
            intent.removeExtra(ChatNotifier.EXTRA_OPEN_CHAT_ID)
        }
    }
}
