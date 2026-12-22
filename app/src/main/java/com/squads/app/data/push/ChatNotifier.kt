package com.squads.app.data.push

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.squads.app.MainActivity
import com.squads.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatNotifier
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        val activeChatId = MutableStateFlow<String?>(null)

        val isAppInForeground = MutableStateFlow(false)

        private val seenIds = LinkedHashSet<String>()

        fun ensureChannel() {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel =
                NotificationChannel(
                    CHANNEL_ID,
                    "Chat messages",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Instant notifications for incoming Teams chat messages"
                }
            manager.createNotificationChannel(channel)
        }

        fun notifyMessage(
            chatId: String,
            messageId: String,
            senderName: String,
            previewText: String,
        ) {
            if (chatId.isBlank()) return
            if (isAppInForeground.value && chatId == activeChatId.value) return
            if (messageId.isNotBlank() && !markSeen(messageId)) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return
            }

            ensureChannel()
            val title = senderName.ifBlank { "New message" }
            val body = previewText.ifBlank { "Sent an attachment" }

            val intent =
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_OPEN_CHAT_ID, chatId)
                }
            val pendingIntent =
                PendingIntent.getActivity(
                    context,
                    notificationIdFor(chatId),
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

            val notification =
                NotificationCompat
                    .Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .build()

            try {
                NotificationManagerCompat.from(context).notify(notificationIdFor(chatId), notification)
            } catch (_: SecurityException) {
            }
        }

        fun cancelForChat(chatId: String) {
            if (chatId.isBlank()) return
            NotificationManagerCompat.from(context).cancel(notificationIdFor(chatId))
        }

        fun cancelAll() {
            synchronized(seenIds) { seenIds.clear() }
            activeChatId.value = null
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.activeNotifications
                .filter { it.notification.channelId == CHANNEL_ID }
                .forEach { manager.cancel(it.tag, it.id) }
        }

        @Synchronized
        private fun markSeen(messageId: String): Boolean {
            if (messageId in seenIds) return false
            seenIds.add(messageId)
            if (seenIds.size > MAX_SEEN) {
                val first = seenIds.iterator().next()
                seenIds.remove(first)
            }
            return true
        }

        private fun notificationIdFor(chatId: String): Int = NOTIFICATION_ID_BASE + (chatId.hashCode() and 0x7FFF)

        companion object {
            const val CHANNEL_ID = "chat_messages"
            const val EXTRA_OPEN_CHAT_ID = "open_chat_id"
            private const val NOTIFICATION_ID_BASE = 41_000
            private const val MAX_SEEN = 128
        }
    }
