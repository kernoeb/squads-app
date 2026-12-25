package com.squads.app.data.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.squads.app.R
import com.squads.app.auth.AuthManager
import com.squads.app.data.TeamsApiClient
import com.squads.app.data.TrouterClient
import com.squads.app.data.mriToObjectId
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Lightweight ForegroundService that keeps the Teams Trouter WebSocket alive
 * without FCM/GMS for instant chat notifications.
 */
@AndroidEntryPoint
class TrouterPushService : Service() {
    @Inject lateinit var calls: com.squads.app.CallLifecycle

    @Inject lateinit var trouterClient: TrouterClient

    @Inject lateinit var authManager: AuthManager

    @Inject lateinit var pushSettings: PushSettings

    @Inject lateinit var chatNotifier: ChatNotifier

    @Inject lateinit var api: TeamsApiClient

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collectorJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        moveToForeground()
        // A boot start has no AuthViewModel to handle session loss.
        serviceScope.observePushSession(
            authManager.isAuthenticated,
            authManager.activeTenantId,
            api.guestTenantRevoked,
            ::stopForLostAccess,
        )
    }

    private fun stopForLostAccess() {
        collectorJob?.cancel()
        calls.hangUp()
        trouterClient.stop()
        chatNotifier.cancelAll()
        stopSelf()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        moveToForeground()
        if (intent?.action == ACTION_STOP || !pushSettings.enabled.value || !canRunPush()) {
            stopSelf()
            return START_NOT_STICKY
        }

        trouterClient.start()
        startEventCollector()
        return START_STICKY
    }

    override fun onDestroy() {
        collectorJob?.cancel()
        serviceScope.cancel()
        foregroundStartPending = false
        stopWhenForeground = false
        super.onDestroy()
    }

    private fun canRunPush(): Boolean = authManager.isAuthenticated.value && !authManager.isDemoMode

    private fun moveToForeground() {
        val notification = buildStatusNotification()
        val serviceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            } else {
                0
            }
        try {
            ServiceCompat.startForeground(this, STATUS_NOTIFICATION_ID, notification, serviceType)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to move push service to foreground: ${e.message}")
            foregroundStartPending = false
            stopSelf()
            return
        }
        foregroundStartPending = false
        if (stopWhenForeground) {
            stopWhenForeground = false
            stopSelf()
        }
    }

    private fun startEventCollector() {
        if (collectorJob?.isActive == true) return
        collectorJob =
            serviceScope.launch {
                trouterClient.events.collect { event ->
                    if (event is TrouterClient.Event.NewMessage && !event.isUpdate) {
                        if (isChannelThread(event.chatId) || isSystemThread(event.chatId)) return@collect
                        val myId = withContext(Dispatchers.Default) { api.resolveCurrentUserId() }
                        val senderId = event.senderMri.mriToObjectId()
                        if (!myId.isNullOrBlank() && senderId.equals(myId, ignoreCase = true)) return@collect
                        chatNotifier.notifyMessage(
                            chatId = event.chatId,
                            messageId = event.messageId,
                            senderName = event.senderName,
                            previewText = event.previewText,
                        )
                    }
                }
            }
    }

    private fun buildStatusNotification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager != null && manager.getNotificationChannel(STATUS_CHANNEL_ID) == null) {
            val channel =
                NotificationChannel(
                    STATUS_CHANNEL_ID,
                    "Background connection",
                    NotificationManager.IMPORTANCE_MIN,
                ).apply {
                    description = "Keeps instant chat notifications active (can be hidden)"
                    setShowBadge(false)
                }
            manager.createNotificationChannel(channel)
        }

        // Tapping opens Android channel settings so the user can hide the status icon (Forkgram pattern)
        val settingsPending =
            PendingIntent.getActivity(
                this,
                STATUS_NOTIFICATION_ID,
                getStatusChannelSettingsIntent(this),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        return NotificationCompat
            .Builder(this, STATUS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Squads connected")
            .setContentText("Tap to hide this notification")
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(settingsPending)
            .build()
    }

    companion object {
        private const val TAG = "TrouterPushService"
        const val STATUS_CHANNEL_ID = "push_service_channel"
        const val STATUS_NOTIFICATION_ID = 40_999
        const val ACTION_START = "com.squads.app.action.START_PUSH"
        const val ACTION_STOP = "com.squads.app.action.STOP_PUSH"

        @Volatile
        private var foregroundStartPending = false

        @Volatile
        private var stopWhenForeground = false

        fun start(context: Context) {
            stopWhenForeground = false
            foregroundStartPending = true
            val intent = Intent(context, TrouterPushService::class.java).setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                foregroundStartPending = false
                Log.w(TAG, "Unable to start TrouterPushService: ${e.message}")
            }
        }

        fun stop(context: Context) {
            if (foregroundStartPending) {
                stopWhenForeground = true
                return
            }
            val intent = Intent(context, TrouterPushService::class.java).setAction(ACTION_STOP)
            runCatching { context.stopService(intent) }
        }

        fun getStatusChannelSettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                putExtra(Settings.EXTRA_CHANNEL_ID, STATUS_CHANNEL_ID)
            }
    }
}

internal fun isChannelThread(chatId: String): Boolean =
    chatId.endsWith("@thread.tacv2", ignoreCase = true) ||
        chatId.endsWith("@thread.skype", ignoreCase = true)

// Teams' own feeds, such as 48:notifications and 48:calllogs. They are not chats the app can open.
internal fun isSystemThread(chatId: String): Boolean = chatId.startsWith("48:")
