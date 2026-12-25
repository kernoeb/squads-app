package com.squads.app.calling.service

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.squads.app.calling.CallEngine
import com.squads.app.calling.CallUiState
import com.squads.app.calling.media.AudioRoute
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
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
    private var lastStartId = 0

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
        lastStartId = startId
        // Android crashes the app if a started service stops before this, even when the call is already over.
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val first = notification(call.value ?: OngoingCall("", "Teams call", "Call ended"), engine.uiState.value.controls())
        try {
            ServiceCompat.startForeground(this, CallNotificationManager.NOTIFICATION_ID, first, type)
        } catch (e: Exception) {
            Log.w("CallService", "Foreground refused: ${e.javaClass.simpleName}")
            synchronized(Companion) { running = false }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (updates?.isActive != true) updates = scope.launch { follow() }
        return START_NOT_STICKY
    }

    private suspend fun follow() {
        combine(call, engine.uiState.map { it.controls() }.distinctUntilChanged(), ::Pair).collect { (current, controls) ->
            if (current != null) {
                val manager = getSystemService(NotificationManager::class.java)
                if (manager.areNotificationsEnabled()) {
                    manager.notify(CallNotificationManager.NOTIFICATION_ID, notification(current, controls))
                }
                return@collect
            }
            val over =
                synchronized(Companion) {
                    (call.value == null).also { if (it) running = false }
                }
            // With the last id, a start that is still on its way keeps the service alive.
            if (over && stopSelfResult(lastStartId)) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
        }
    }

    private fun notification(
        call: OngoingCall,
        controls: Controls,
    ) = notifications.buildOngoingNotification(
        call.title,
        call.subtitle,
        call.connectedAtMs,
        call.session,
        controls.muted,
        controls.speaker,
        controls.canSwitch,
    )

    private data class Controls(
        val muted: Boolean,
        val speaker: Boolean,
        val canSwitch: Boolean,
    )

    private fun CallUiState.controls(): Controls {
        val speaker = activeRoute == AudioRoute.SPEAKER
        val target = if (speaker) AudioRoute.EARPIECE else AudioRoute.SPEAKER
        return Controls(isMuted, speaker, target in availableRoutes)
    }

    companion object {
        private val call = MutableStateFlow<OngoingCall?>(null)
        private var running = false

        /** Starts the service for a new call, or updates the notification of the running one. */
        @Synchronized internal fun show(
            context: Context,
            ongoing: OngoingCall,
        ) {
            call.value = ongoing
            if (running) return
            running =
                runCatching { ContextCompat.startForegroundService(context, Intent(context, CallForegroundService::class.java)) }
                    .onFailure { Log.w("CallService", "Start refused: ${it.javaClass.simpleName}") }
                    .isSuccess
        }

        @Synchronized internal fun stop() {
            call.value = null
        }
    }
}

internal data class OngoingCall(
    val session: String,
    val title: String,
    val subtitle: String,
    val connectedAtMs: Long? = null,
)
