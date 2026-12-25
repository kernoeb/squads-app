package com.squads.app.calling.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import com.squads.app.calls.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CallNotificationManager
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        fun ensureChannels() {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val incoming =
                NotificationChannel(
                    CHANNEL_INCOMING,
                    "Incoming calls",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Incoming Microsoft Teams calls"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setSound(
                        Settings.System.DEFAULT_RINGTONE_URI,
                        AudioAttributes
                            .Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0, 1000, 1000)
                }
            val ongoing =
                NotificationChannel(
                    CHANNEL_ONGOING,
                    "Ongoing calls",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Active Microsoft Teams call status"
                }
            manager.createNotificationChannel(incoming)
            manager.createNotificationChannel(ongoing)
        }

        // Ringing doesn't capture audio. A phoneCall foreground service would require
        // the default dialer role or a self-managed Telecom account on Android 14+.
        fun showIncoming(
            callerName: String,
            subtitle: String,
        ) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            if (manager.areNotificationsEnabled()) {
                manager.notify(INCOMING_ID, buildIncomingNotification(callerName, subtitle))
            }
        }

        fun dismissIncoming() {
            context.getSystemService(NotificationManager::class.java)?.cancel(INCOMING_ID)
        }

        private fun buildIncomingNotification(
            callerName: String,
            subtitle: String,
        ): Notification {
            ensureChannels()
            val openIntent =
                PendingIntent.getActivity(
                    context,
                    REQ_OPEN,
                    requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)).apply {
                        action = ACTION_OPEN_CALL
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val answerIntent =
                if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    openIntent
                } else {
                    PendingIntent.getBroadcast(
                        context,
                        REQ_ANSWER,
                        Intent(context, CallActionReceiver::class.java).setAction(ACTION_ANSWER),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                }
            val declineIntent =
                PendingIntent.getBroadcast(
                    context,
                    REQ_DECLINE,
                    Intent(context, CallActionReceiver::class.java).setAction(ACTION_DECLINE),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val caller =
                Person
                    .Builder()
                    .setName(callerName)
                    .setImportant(true)
                    .build()
            return NotificationCompat
                .Builder(context, CHANNEL_INCOMING)
                .setSmallIcon(R.drawable.ic_call_phone_call)
                .setContentTitle(callerName)
                .setContentText(subtitle)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openIntent)
                .setFullScreenIntent(openIntent, true)
                .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, declineIntent, answerIntent))
                .build()
                // Repeats the ringtone and the vibration until the call is answered or dismissed.
                .apply { flags = flags or Notification.FLAG_INSISTENT }
        }

        fun buildOngoingNotification(
            title: String,
            statusText: String,
            connectedAtMs: Long?,
            session: String,
            muted: Boolean,
            speaker: Boolean,
            canSwitch: Boolean,
        ): Notification {
            ensureChannels()
            val openIntent =
                PendingIntent.getActivity(
                    context,
                    REQ_OPEN,
                    requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)).apply {
                        action = ACTION_OPEN_CALL
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            fun control(action: String) =
                PendingIntent.getBroadcast(
                    context,
                    REQ_HANGUP,
                    Intent(context, CallActionReceiver::class.java).setAction(action).setData(Uri.fromParts("squads-call", session, null)),
                    PendingIntent.FLAG_IMMUTABLE,
                )
            val hangupIntent = control(ACTION_HANGUP)
            val peer =
                Person
                    .Builder()
                    .setName(title)
                    .setImportant(true)
                    .build()
            return NotificationCompat
                .Builder(context, CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ic_call_phone_call)
                .setContentTitle(title)
                .setContentText(statusText)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openIntent)
                .apply {
                    if (connectedAtMs != null) {
                        addAction(
                            if (muted) R.drawable.ic_call_microphone_off else R.drawable.ic_call_microphone,
                            if (muted) "Unmute" else "Mute",
                            control(if (muted) ACTION_UNMUTE else ACTION_MUTE),
                        )
                        if (canSwitch) {
                            addAction(
                                if (speaker) R.drawable.ic_call_phone else R.drawable.ic_call_volume,
                                if (speaker) "Earpiece" else "Speaker",
                                control(if (speaker) ACTION_EARPIECE else ACTION_SPEAKER),
                            )
                        }
                        setWhen(connectedAtMs)
                        setUsesChronometer(true)
                    }
                }.setStyle(NotificationCompat.CallStyle.forOngoingCall(peer, hangupIntent))
                .build()
        }

        companion object {
            private const val INCOMING_ID = 4202
            const val NOTIFICATION_ID = 4201
            const val CHANNEL_INCOMING = "calls_ringing"
            const val CHANNEL_ONGOING = "calls_ongoing"
            const val ACTION_OPEN_CALL = "com.squads.app.ACTION_OPEN_CALL"
            const val ACTION_ANSWER = "com.squads.app.ACTION_CALL_ANSWER"
            const val ACTION_DECLINE = "com.squads.app.ACTION_CALL_DECLINE"
            const val ACTION_MUTE = "com.squads.app.MUTE"
            const val ACTION_UNMUTE = "com.squads.app.UNMUTE"
            const val ACTION_SPEAKER = "com.squads.app.SPEAKER"
            const val ACTION_EARPIECE = "com.squads.app.EARPIECE"
            const val ACTION_HANGUP = "com.squads.app.ACTION_CALL_HANGUP"
            private const val REQ_OPEN = 100
            private const val REQ_ANSWER = 101
            private const val REQ_DECLINE = 102
            private const val REQ_HANGUP = 103
        }
    }
