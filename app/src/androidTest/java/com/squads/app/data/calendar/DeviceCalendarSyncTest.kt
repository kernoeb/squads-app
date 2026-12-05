package com.squads.app.data.calendar

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceCalendarSyncTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(*DeviceCalendarSync.PERMISSIONS)

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    // Its own account, so the test never deletes the calendar the dev app syncs.
    private val sync = DeviceCalendarSync(context, "${context.packageName}.test")

    private fun event(
        id: String,
        title: String = id,
        reminder: Int? = 10,
    ) = DeviceEvent(
        syncId = id,
        title = title,
        description = null,
        location = null,
        startMillis = 1_800_000_000_000,
        endMillis = 1_800_000_000_000 + 30 * 60_000,
        isAllDay = false,
        reminderMinutes = reminder,
    )

    @After
    fun cleanUp() = sync.deleteCalendar()

    @Test
    fun syncTwiceThenDeleteCalendar() {
        val calendarId = sync.ensureCalendar()
        assertEquals(calendarId, sync.ensureCalendar())

        sync.apply(calendarId, planFullSync(sync.existingRows(calendarId), listOf(event("a"), event("b"))))
        assertEquals(setOf("a", "b"), sync.existingRows(calendarId).map { it.syncId }.toSet())

        val changes = listOf(CalendarChange.Upsert(event("a", title = "A2", reminder = null)), CalendarChange.Remove("b"))
        sync.apply(calendarId, planDelta(sync.existingRows(calendarId), changes))
        assertEquals(listOf("a"), sync.existingRows(calendarId).map { it.syncId })

        sync.deleteCalendar()
        assertFalse(sync.calendarExists())
    }

    @Test
    fun largeSyncSplitsIntoBatches() {
        val calendarId = sync.ensureCalendar()
        val events = (1..450).map { event("e$it") }
        sync.apply(calendarId, planFullSync(emptyList(), events))
        assertEquals(450, sync.existingRows(calendarId).size)
        assertTrue(sync.calendarExists())
    }
}
