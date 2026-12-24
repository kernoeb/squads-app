package com.squads.app.calling.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.squads.app.calling.CallEngine
import com.squads.app.calling.media.AudioRoute
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class CallForegroundService : Service() {
    @Inject lateinit var notifications: CallNotificationManager

    @Inject lateinit var engine: CallEngine
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var updates: Job? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Teams call"
        val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE) ?: "In call"
        val connectedAt = intent?.getLongExtra(EXTRA_CONNECTED_AT, 0L)?.takeIf { it > 0L }

        val session = intent?.getStringExtra(EXTRA_SESSION)
        if (session == null || engine.notificationSession != session) {
            if (engine.notificationSession != null) return START_NOT_STICKY
            stopSelf(startId)
            return START_NOT_STICKY
        }
        updates?.cancel()
        var started = false
        updates =
            scope.launch {
                engine.uiState
                    .map { state ->
                        val speaker = state.activeRoute == AudioRoute.SPEAKER
                        val target = if (speaker) AudioRoute.EARPIECE else AudioRoute.SPEAKER
                        Triple(state.isMuted, speaker, target in state.availableRoutes)
                    }.distinctUntilChanged()
                    .collect { (muted, speaker, canSwitch) ->
                        if (engine.notificationSession != session) return@collect
                        val notification =
                            notifications.buildOngoingNotification(
                                title,
                                subtitle,
                                connectedAt,
                                session,
                                muted,
                                speaker,
                                canSwitch,
                            )
                        val serviceType = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                        val id = CallNotificationManager.NOTIFICATION_ID
                        if (!started) {
                            try {
                                ServiceCompat.startForeground(this@CallForegroundService, id, notification, serviceType)
                                started = true
                            } catch (_: Exception) {
                                stopSelf(startId)
                            }
                        } else {
                            val manager = getSystemService(NotificationManager::class.java)
                            if (manager.areNotificationsEnabled()) manager.notify(id, notification)
                        }
                    }
            }
        return START_NOT_STICKY
    }

    companion object {
        private const val EXTRA_SESSION = "session"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_CONNECTED_AT = "connected_at"

        fun updateOngoing(
            context: Context,
            session: String?,
            title: String,
            subtitle: String,
            connectedAtMs: Long? = null,
        ) {
            if (session == null) return
            val intent =
                Intent(context, CallForegroundService::class.java).apply {
                    putExtra(EXTRA_SESSION, session)
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_SUBTITLE, subtitle)
                    if (connectedAtMs != null) putExtra(EXTRA_CONNECTED_AT, connectedAtMs)
                }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallForegroundService::class.java))
        }
    }
}
