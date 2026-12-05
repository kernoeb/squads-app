package com.squads.app.data.calendar

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class CalendarChangesTest {
    private fun millis(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun upsert(json: String): DeviceEvent {
        val change = parseCalendarChange(JSONObject(json))
        assertInstanceOf(CalendarChange.Upsert::class.java, change)
        return (change as CalendarChange.Upsert).event
    }

    private fun event(id: String) =
        DeviceEvent(
            syncId = id,
            title = id,
            description = null,
            location = null,
            startMillis = 0,
            endMillis = 1,
            isAllDay = false,
            reminderMinutes = null,
        )

    @Test
    fun `timed event in UTC keeps its exact times`() {
        val e =
            upsert(
                """
                {"id":"a","subject":"Standup",
                 "start":{"dateTime":"2026-12-05T09:00:00.0000000","timeZone":"UTC"},
                 "end":{"dateTime":"2026-12-05T09:30:00.0000000","timeZone":"UTC"},
                 "location":{"displayName":"Room 1"},
                 "isReminderOn":true,"reminderMinutesBeforeStart":10}
                """,
            )
        assertEquals("Standup", e.title)
        assertEquals(millis("2026-12-05T09:00:00Z"), e.startMillis)
        assertEquals(millis("2026-12-05T09:30:00Z"), e.endMillis)
        assertEquals("Room 1", e.location)
        assertEquals(10, e.reminderMinutes)
        assertEquals(false, e.isAllDay)
    }

    @Test
    fun `time in another zone is converted to UTC`() {
        val e =
            upsert(
                """
                {"id":"a","start":{"dateTime":"2026-12-05T10:00:00","timeZone":"Europe/Paris"},
                 "end":{"dateTime":"2026-12-05T11:00:00","timeZone":"Europe/Paris"}}
                """,
            )
        assertEquals(millis("2026-12-05T09:00:00Z"), e.startMillis)
    }

    @Test
    fun `all-day event at UTC midnight stays on its day`() {
        val e =
            upsert(
                """
                {"id":"a","isAllDay":true,
                 "start":{"dateTime":"2026-12-05T00:00:00.0000000","timeZone":"UTC"},
                 "end":{"dateTime":"2026-12-06T00:00:00.0000000","timeZone":"UTC"}}
                """,
            )
        assertTrue(e.isAllDay)
        assertEquals(millis("2026-12-05T00:00:00Z"), e.startMillis)
        assertEquals(millis("2026-12-06T00:00:00Z"), e.endMillis)
    }

    @Test
    fun `all-day event shifted by a time zone is rounded back to midnight`() {
        val e =
            upsert(
                """
                {"id":"a","isAllDay":true,
                 "start":{"dateTime":"2026-12-04T23:00:00.0000000","timeZone":"UTC"},
                 "end":{"dateTime":"2026-12-06T23:00:00.0000000","timeZone":"UTC"}}
                """,
            )
        assertEquals(millis("2026-12-05T00:00:00Z"), e.startMillis)
        assertEquals(millis("2026-12-07T00:00:00Z"), e.endMillis)
    }

    @Test
    fun `all-day event past UTC+12 uses the device zone`() {
        val e =
            parseCalendarChange(
                JSONObject(
                    """
                    {"id":"a","isAllDay":true,
                     "start":{"dateTime":"2026-12-04T11:00:00.0000000","timeZone":"UTC"},
                     "end":{"dateTime":"2026-12-05T11:00:00.0000000","timeZone":"UTC"}}
                    """,
                ),
                deviceZone = java.time.ZoneId.of("Pacific/Auckland"),
            )
        val event = (e as CalendarChange.Upsert).event
        assertEquals(millis("2026-12-05T00:00:00Z"), event.startMillis)
        assertEquals(millis("2026-12-06T00:00:00Z"), event.endMillis)
    }

    @Test
    fun `JSON null fields do not become the text null`() {
        val e =
            upsert(
                """
                {"id":"a","subject":null,"bodyPreview":null,"location":{"displayName":null},
                 "onlineMeeting":{"joinUrl":null},
                 "start":{"dateTime":"2026-12-05T09:00:00","timeZone":null},
                 "end":{"dateTime":"2026-12-05T10:00:00","timeZone":"UTC"}}
                """,
            )
        assertEquals("(No subject)", e.title)
        assertNull(e.description)
        assertNull(e.location)
        assertEquals(millis("2026-12-05T09:00:00Z"), e.startMillis)
    }

    @Test
    fun `all-day event with no length lasts one day`() {
        val e =
            upsert(
                """
                {"id":"a","isAllDay":true,
                 "start":{"dateTime":"2026-12-05T00:00:00","timeZone":"UTC"},
                 "end":{"dateTime":"2026-12-05T00:00:00","timeZone":"UTC"}}
                """,
            )
        assertEquals(millis("2026-12-06T00:00:00Z"), e.endMillis)
    }

    @Test
    fun `description holds the join link then the preview`() {
        val e =
            upsert(
                """
                {"id":"a","subject":" ","bodyPreview":"Agenda",
                 "onlineMeeting":{"joinUrl":"https://teams.microsoft.com/l/meetup-join/x"},
                 "start":{"dateTime":"2026-12-05T09:00:00","timeZone":"UTC"},
                 "end":{"dateTime":"2026-12-05T10:00:00","timeZone":"UTC"}}
                """,
            )
        assertEquals("(No subject)", e.title)
        assertEquals("https://teams.microsoft.com/l/meetup-join/x\n\nAgenda", e.description)
        assertNull(e.reminderMinutes)
    }

    @Test
    fun `removed and cancelled events become removals`() {
        assertEquals(
            CalendarChange.Remove("a"),
            parseCalendarChange(JSONObject("""{"id":"a","@removed":{"reason":"deleted"}}""")),
        )
        assertEquals(
            CalendarChange.Remove("b"),
            parseCalendarChange(
                JSONObject(
                    """{"id":"b","isCancelled":true,"start":{"dateTime":"2026-12-05T09:00:00","timeZone":"UTC"}}""",
                ),
            ),
        )
    }

    @Test
    fun `event without id or start is skipped`() {
        assertNull(parseCalendarChange(JSONObject("""{"subject":"x"}""")))
        assertNull(parseCalendarChange(JSONObject("""{"id":"a"}""")))
    }

    @Test
    fun `full sync inserts new, updates known and deletes the rest`() {
        val plan =
            planFullSync(
                existing = listOf(ExistingRow(1, "keep"), ExistingRow(2, "gone")),
                events = listOf(event("keep"), event("new")),
            )
        assertEquals(listOf("new"), plan.inserts.map { it.syncId })
        assertEquals(listOf(1L to "keep"), plan.updates.map { it.first to it.second.syncId })
        assertEquals(listOf(2L), plan.deletes)
    }

    @Test
    fun `full sync removes duplicate rows for one event`() {
        val plan =
            planFullSync(
                existing = listOf(ExistingRow(1, "a"), ExistingRow(2, "a")),
                events = listOf(event("a")),
            )
        assertEquals(listOf(1L), plan.updates.map { it.first })
        assertEquals(listOf(2L), plan.deletes)
        assertTrue(plan.inserts.isEmpty())
    }

    @Test
    fun `delta sync applies only the changes`() {
        val plan =
            planDelta(
                existing = listOf(ExistingRow(1, "changed"), ExistingRow(2, "removed"), ExistingRow(3, "untouched")),
                changes =
                    listOf(
                        CalendarChange.Upsert(event("changed")),
                        CalendarChange.Remove("removed"),
                        CalendarChange.Upsert(event("new")),
                        CalendarChange.Remove("unknown"),
                    ),
            )
        assertEquals(listOf("new"), plan.inserts.map { it.syncId })
        assertEquals(listOf(1L), plan.updates.map { it.first })
        assertEquals(listOf(2L), plan.deletes)
    }

    @Test
    fun `delta sync keeps the last change for an id`() {
        val plan =
            planDelta(
                existing = emptyList(),
                changes = listOf(CalendarChange.Upsert(event("a")), CalendarChange.Remove("a"), CalendarChange.Upsert(event("b"))),
            )
        assertEquals(listOf("b"), plan.inserts.map { it.syncId })
        assertTrue(plan.isEmptyExceptInserts())
    }

    @Test
    fun `nothing to do gives an empty plan`() {
        assertTrue(planDelta(listOf(ExistingRow(1, "a")), emptyList()).isEmpty)
    }

    private fun SyncPlan.isEmptyExceptInserts() = updates.isEmpty() && deletes.isEmpty()
}
