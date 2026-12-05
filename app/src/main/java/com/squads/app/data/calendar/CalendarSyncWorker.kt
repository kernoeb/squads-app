package com.squads.app.data.calendar

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.squads.app.auth.AuthManager
import com.squads.app.data.CalendarApi
import com.squads.app.data.EventChanges
import com.squads.app.data.HttpException
import com.squads.app.data.SessionExpiredException
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.coroutines.cancellation.CancellationException

@HiltWorker
class CalendarSyncWorker
    @AssistedInject
    constructor(
        @Assisted context: Context,
        @Assisted params: WorkerParameters,
        private val calendarApi: CalendarApi,
        private val deviceCalendar: DeviceCalendarSync,
        private val settings: SyncSettings,
        private val authManager: AuthManager,
        private val scheduler: CalendarSyncScheduler,
    ) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            if (!settings.enabled.value) return Result.success()
            if (!authManager.isAuthenticated.value || authManager.isDemoMode) return Result.success()
            if (!deviceCalendar.hasPermission()) {
                settings.onError(PERMISSION_ERROR)
                return Result.failure()
            }
            return try {
                // The periodic and the one-time job can overlap. One at a time, so an older fetch never lands last.
                syncMutex.withLock { sync() }
                Result.success()
            } catch (_: SessionExpiredException) {
                scheduler.disable()
                Result.failure()
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpException) {
                Log.w(TAG, "Calendar sync failed: ${e.summary}")
                settings.onError("Sync failed (${e.summary})")
                if (e.code == 429 || e.code >= 500) Result.retry() else Result.failure()
            } catch (_: IOException) {
                settings.onError("Sync failed: network error")
                Result.retry()
            } catch (e: Exception) {
                Log.w(TAG, "Calendar sync failed: ${e.javaClass.simpleName}")
                settings.onError("Sync failed")
                Result.failure()
            }
        }

        private suspend fun sync() {
            val now = Instant.now()
            val deltaLink = settings.deltaLink
            var fullSync =
                deltaLink == null ||
                    now.toEpochMilli() - settings.lastFullSyncAt > FULL_SYNC_INTERVAL_MS ||
                    withContext(Dispatchers.IO) { !deviceCalendar.calendarExists() }

            var result =
                try {
                    fetch(if (fullSync) null else deltaLink, now)
                } catch (e: HttpException) {
                    // 410 means Graph dropped the delta state: start again from a full sync.
                    if (e.code != 410 || fullSync) throw e
                    fullSync = true
                    fetch(null, now)
                }
            if (!fullSync && result.needsFullSync) {
                fullSync = true
                result = fetch(null, now)
            }

            withContext(Dispatchers.IO) {
                deviceCalendar.lock.withLock {
                    // The user may have turned sync off while we were fetching.
                    if (!settings.enabled.value) return@withLock
                    val calendarId = deviceCalendar.ensureCalendar()
                    val existing = deviceCalendar.existingRows(calendarId)
                    val plan =
                        if (fullSync) {
                            val events = planDelta(emptyList(), result.changes).inserts
                            planFullSync(existing, events)
                        } else {
                            planDelta(existing, result.changes)
                        }
                    if (!plan.isEmpty) deviceCalendar.apply(calendarId, plan)
                    settings.onSynced(result.deltaLink, fullSync)
                }
            }
        }

        private suspend fun fetch(
            deltaLink: String?,
            now: Instant,
        ): EventChanges {
            val today = now.truncatedTo(ChronoUnit.DAYS)
            return calendarApi.getEventChanges(
                deltaLink = deltaLink,
                from = today.minus(DAYS_BEFORE, ChronoUnit.DAYS),
                to = today.plus(DAYS_AFTER, ChronoUnit.DAYS),
            )
        }

        companion object {
            const val PERMISSION_ERROR = "Calendar access is off. Allow it in the Android settings for Squads."
            private const val TAG = "CalendarSync"
            private const val DAYS_BEFORE = 7L
            private const val DAYS_AFTER = 28L
            private val syncMutex = Mutex()

            // A delta link keeps the window of its first request, so a daily full sync moves it forward.
            private const val FULL_SYNC_INTERVAL_MS = 24 * 60 * 60 * 1000L
        }
    }
