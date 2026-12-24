package com.squads.app.calling.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class CallForegroundService : Service() {
    @Inject lateinit var notifications: CallNotificationManager

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Teams call"
        val subtitle = intent?.getStringExtra(EXTRA_SUBTITLE) ?: "In call"
        val connectedAt = intent?.getLongExtra(EXTRA_CONNECTED_AT, 0L)?.takeIf { it > 0L }

        val notification = notifications.buildOngoingNotification(title, subtitle, connectedAt)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0

        try {
            ServiceCompat.startForeground(this, CallNotificationManager.NOTIFICATION_ID, notification, serviceType)
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_CONNECTED_AT = "connected_at"

        fun updateOngoing(
            context: Context,
            title: String,
            subtitle: String,
            connectedAtMs: Long? = null,
        ) {
            val intent =
                Intent(context, CallForegroundService::class.java).apply {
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
