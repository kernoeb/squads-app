package com.squads.app.data.calendar

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CalendarSyncScheduler
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val settings: SyncSettings,
        private val deviceCalendar: DeviceCalendarSync,
    ) {
        private val workManager get() = WorkManager.getInstance(context)

        @Volatile
        private var lastSyncRequest = 0L

        fun enable() {
            settings.setEnabled(true)
            lastSyncRequest = 0L
            onAppStart()
        }

        /** Syncs at once when the app opens, and makes sure the periodic job exists. */
        fun onAppStart() {
            if (!settings.enabled.value) return
            val now = System.currentTimeMillis()
            if (now - lastSyncRequest < MIN_FOREGROUND_GAP_MS) return
            lastSyncRequest = now

            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            workManager.enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CalendarSyncWorker>(15, TimeUnit.MINUTES)
                    // The one-time request below already syncs now.
                    .setInitialDelay(15, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .build(),
            )
            workManager.enqueueUniqueWork(
                ONE_TIME_WORK,
                // KEEP would leave a retry waiting in backoff, so opening the app would not sync.
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CalendarSyncWorker>().setConstraints(constraints).build(),
            )
        }

        /** Stops the sync and deletes the calendar and its events from the device. */
        suspend fun disable() {
            settings.setEnabled(false)
            workManager.cancelUniqueWork(PERIODIC_WORK)
            workManager.cancelUniqueWork(ONE_TIME_WORK)
            // The worker that calls this is cancelled just above, and must still delete the calendar.
            withContext(NonCancellable + Dispatchers.IO) {
                deviceCalendar.lock.withLock {
                    // Under the lock, so a sync that is still writing cannot save its state after this.
                    settings.clear()
                    if (!deviceCalendar.hasPermission()) return@withLock
                    try {
                        deviceCalendar.deleteCalendar()
                    } catch (e: Exception) {
                        Log.w(TAG, "Could not delete the device calendar: ${e.javaClass.simpleName}")
                    }
                }
            }
        }

        private companion object {
            const val TAG = "CalendarSync"
            const val PERIODIC_WORK = "calendar-sync"
            const val ONE_TIME_WORK = "calendar-sync-now"
            const val MIN_FOREGROUND_GAP_MS = 60_000L
        }
    }
