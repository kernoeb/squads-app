package com.squads.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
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
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var calendarSync: CalendarSyncScheduler

    @Inject lateinit var authManager: AuthManager

    @Inject lateinit var pushSettings: PushSettings

    @Inject lateinit var calls: com.squads.app.CallLifecycle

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
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                authManager.isAuthenticated.collect { signedIn ->
                    if (signedIn && pushSettings.enabled.value && !authManager.isDemoMode) {
                        TrouterPushService.start(this@MainActivity)
                    }
                }
            }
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
        chatNotifier.isAppInForeground.value = true
        chatNotifier.activeChatId.value?.let { chatNotifier.cancelForChat(it) }
        calls.setAppInBackground(false)
        trouterClient.setBackgroundMode(false)
        calendarSync.onAppStart()
    }

    override fun onStop() {
        super.onStop()
        chatNotifier.isAppInForeground.value = false
        calls.setAppInBackground(true)
        trouterClient.setBackgroundMode(true)
    }

    private fun extractPendingChatId(intent: Intent?) {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val chatId = intent.getStringExtra(ChatNotifier.EXTRA_OPEN_CHAT_ID)
        if (!chatId.isNullOrBlank()) {
            pendingChatId.value = chatId
            intent.removeExtra(ChatNotifier.EXTRA_OPEN_CHAT_ID)
        }
    }
}
