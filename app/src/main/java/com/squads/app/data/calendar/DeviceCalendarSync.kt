package com.squads.app.data.calendar

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject
import javax.inject.Singleton

/** Reads and writes the read-only "Squads" calendar in the Android calendar provider. */
@Singleton
class DeviceCalendarSync
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        /** Held while the calendar is written or deleted, so two syncs never insert the same event. */
        val lock = Mutex()

        private val resolver get() = context.contentResolver

        // The package name keeps the dev and release builds from sharing one calendar.
        private val accountName: String get() = context.packageName

        fun hasPermission(): Boolean =
            PERMISSIONS.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

        fun calendarExists(): Boolean = findCalendarId() != null

        fun ensureCalendar(): Long {
            findCalendarId()?.let { return it }
            val values =
                ContentValues().apply {
                    put(Calendars.ACCOUNT_NAME, accountName)
                    put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                    put(Calendars.NAME, accountName)
                    put(Calendars.CALENDAR_DISPLAY_NAME, context.applicationInfo.loadLabel(context.packageManager).toString())
                    put(Calendars.CALENDAR_COLOR, CALENDAR_COLOR)
                    put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_READ)
                    put(Calendars.OWNER_ACCOUNT, accountName)
                    put(Calendars.VISIBLE, 1)
                    put(Calendars.SYNC_EVENTS, 1)
                    put(Calendars.CALENDAR_TIME_ZONE, "UTC")
                }
            val uri = resolver.insert(asSyncAdapter(Calendars.CONTENT_URI), values) ?: error("Calendar insert failed")
            return uri.lastPathSegment?.toLong() ?: error("Calendar insert returned no id")
        }

        fun existingRows(calendarId: Long): List<ExistingRow> {
            val rows = mutableListOf<ExistingRow>()
            resolver
                .query(
                    asSyncAdapter(Events.CONTENT_URI),
                    arrayOf(Events._ID, Events._SYNC_ID),
                    "${Events.CALENDAR_ID} = ?",
                    arrayOf(calendarId.toString()),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val syncId = cursor.getString(1) ?: continue
                        rows += ExistingRow(rowId = cursor.getLong(0), syncId = syncId)
                    }
                }
            return rows
        }

        fun apply(
            calendarId: Long,
            plan: SyncPlan,
        ) {
            val batches = mutableListOf(ArrayList<ContentProviderOperation>())

            // Each group goes in one batch whole, because a back reference counts from the batch start.
            fun add(group: (firstIndex: Int) -> List<ContentProviderOperation>) {
                if (batches.last().size >= BATCH_SIZE) batches += ArrayList<ContentProviderOperation>()
                val batch = batches.last()
                batch += group(batch.size)
            }

            for (rowId in plan.deletes) {
                add { listOf(ContentProviderOperation.newDelete(eventUri(rowId)).build()) }
            }
            for ((rowId, event) in plan.updates) {
                add {
                    listOfNotNull(
                        ContentProviderOperation.newUpdate(eventUri(rowId)).withValues(event.toValues(calendarId)).build(),
                        ContentProviderOperation
                            .newDelete(asSyncAdapter(Reminders.CONTENT_URI))
                            .withSelection("${Reminders.EVENT_ID} = ?", arrayOf(rowId.toString()))
                            .build(),
                        event.reminderMinutes?.let { reminderInsert(it).withValue(Reminders.EVENT_ID, rowId).build() },
                    )
                }
            }
            for (event in plan.inserts) {
                add { eventIndex ->
                    listOfNotNull(
                        ContentProviderOperation
                            .newInsert(
                                asSyncAdapter(Events.CONTENT_URI),
                            ).withValues(event.toValues(calendarId))
                            .build(),
                        event.reminderMinutes?.let { reminderInsert(it).withValueBackReference(Reminders.EVENT_ID, eventIndex).build() },
                    )
                }
            }
            for (batch in batches) {
                if (batch.isNotEmpty()) resolver.applyBatch(CalendarContract.AUTHORITY, batch)
            }
        }

        fun deleteCalendar() {
            resolver.delete(
                asSyncAdapter(Calendars.CONTENT_URI),
                "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?",
                arrayOf(accountName, CalendarContract.ACCOUNT_TYPE_LOCAL),
            )
        }

        private fun findCalendarId(): Long? =
            resolver
                .query(
                    asSyncAdapter(Calendars.CONTENT_URI),
                    arrayOf(Calendars._ID),
                    "${Calendars.ACCOUNT_NAME} = ? AND ${Calendars.ACCOUNT_TYPE} = ?",
                    arrayOf(accountName, CalendarContract.ACCOUNT_TYPE_LOCAL),
                    null,
                )?.use { if (it.moveToFirst()) it.getLong(0) else null }

        private fun eventUri(rowId: Long): Uri =
            asSyncAdapter(
                Events.CONTENT_URI
                    .buildUpon()
                    .appendPath(rowId.toString())
                    .build(),
            )

        private fun reminderInsert(minutes: Int) =
            ContentProviderOperation
                .newInsert(asSyncAdapter(Reminders.CONTENT_URI))
                .withValue(Reminders.MINUTES, minutes)
                .withValue(Reminders.METHOD, Reminders.METHOD_ALERT)

        private fun DeviceEvent.toValues(calendarId: Long) =
            ContentValues().apply {
                put(Events.CALENDAR_ID, calendarId)
                put(Events._SYNC_ID, syncId)
                put(Events.TITLE, title)
                put(Events.DESCRIPTION, description)
                put(Events.EVENT_LOCATION, location)
                put(Events.DTSTART, startMillis)
                put(Events.DTEND, endMillis)
                put(Events.ALL_DAY, if (isAllDay) 1 else 0)
                put(Events.EVENT_TIMEZONE, "UTC")
                put(Events.HAS_ALARM, if (reminderMinutes != null) 1 else 0)
            }

        private fun asSyncAdapter(uri: Uri): Uri =
            uri
                .buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Calendars.ACCOUNT_NAME, accountName)
                .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
                .build()

        companion object {
            val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            private const val BATCH_SIZE = 200
            private val CALENDAR_COLOR = Color.rgb(0x5B, 0x5F, 0xC7)
        }
    }
