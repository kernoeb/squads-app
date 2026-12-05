package com.squads.app.data.calendar

import com.squads.app.data.str
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** One event as it is written to the Android calendar. Times are epoch millis in UTC. */
data class DeviceEvent(
    val syncId: String,
    val title: String,
    val description: String?,
    val location: String?,
    val startMillis: Long,
    val endMillis: Long,
    val isAllDay: Boolean,
    val reminderMinutes: Int?,
)

sealed interface CalendarChange {
    val syncId: String

    data class Upsert(
        val event: DeviceEvent,
    ) : CalendarChange {
        override val syncId: String get() = event.syncId
    }

    data class Remove(
        override val syncId: String,
    ) : CalendarChange
}

/** A row already in the Android calendar. */
data class ExistingRow(
    val rowId: Long,
    val syncId: String,
)

data class SyncPlan(
    val inserts: List<DeviceEvent>,
    val updates: List<Pair<Long, DeviceEvent>>,
    val deletes: List<Long>,
) {
    val isEmpty: Boolean get() = inserts.isEmpty() && updates.isEmpty() && deletes.isEmpty()
}

/** Maps one item of a Graph `calendarView/delta` page, or null if it has no id. */
fun parseCalendarChange(
    json: JSONObject,
    deviceZone: ZoneId = ZoneId.systemDefault(),
): CalendarChange? {
    val id = json.str("id")
    if (id.isEmpty()) return null
    if (json.has("@removed") || json.optBoolean("isCancelled", false)) return CalendarChange.Remove(id)

    val start = parseGraphTime(json.optJSONObject("start")) ?: return null
    val end = parseGraphTime(json.optJSONObject("end")) ?: start
    val isAllDay = json.optBoolean("isAllDay", false)

    val startMillis: Long
    val endMillis: Long
    if (isAllDay) {
        startMillis = allDayUtcMidnight(start, deviceZone).toEpochMilli()
        val roundedEnd = allDayUtcMidnight(end, deviceZone).toEpochMilli()
        endMillis = if (roundedEnd > startMillis) roundedEnd else startMillis + Duration.ofDays(1).toMillis()
    } else {
        startMillis = start.toEpochMilli()
        endMillis = maxOf(end.toEpochMilli(), startMillis)
    }

    val joinUrl = json.optJSONObject("onlineMeeting")?.str("joinUrl").orEmpty()
    val preview = json.str("bodyPreview").trim()
    val description = listOf(joinUrl, preview).filter { it.isNotEmpty() }.joinToString("\n\n")

    return CalendarChange.Upsert(
        DeviceEvent(
            syncId = id,
            title = json.str("subject").ifBlank { "(No subject)" },
            description = description.ifEmpty { null },
            location =
                json
                    .optJSONObject("location")
                    ?.str("displayName")
                    ?.ifBlank { null },
            startMillis = startMillis,
            endMillis = endMillis,
            isAllDay = isAllDay,
            reminderMinutes =
                if (json.optBoolean("isReminderOn", false)) {
                    json.optInt("reminderMinutesBeforeStart", 15)
                } else {
                    null
                },
        ),
    )
}

/**
 * Changes from Graph delta items. [needsFullSync] is true when a recurring series changed:
 * its occurrences then need details from a master the delta may not send again.
 */
data class ParsedItems(
    val changes: List<CalendarChange>,
    val needsFullSync: Boolean,
)

/** Maps the items of Graph `calendarView/delta` pages. Occurrences take their details from their series master. */
fun parseCalendarItems(
    items: List<JSONObject>,
    deviceZone: ZoneId = ZoneId.systemDefault(),
): ParsedItems {
    // Delta sends the series master with the start of the series, and occurrences with only their times.
    val masters = items.filter { it.str("type") == "seriesMaster" && !it.has("@removed") }.associateBy { it.str("id") }
    var orphanOccurrence = false
    val changes =
        items.mapNotNull { item ->
            when {
                item.has("@removed") -> parseCalendarChange(item, deviceZone)
                item.str("type") == "seriesMaster" -> null
                item.str("type") == "occurrence" -> {
                    val master = masters[item.str("seriesMasterId")]
                    if (master == null) orphanOccurrence = true
                    // Without its master, keep the meeting with its own times: an untitled event beats a missing one.
                    parseCalendarChange(if (master == null) item else occurrenceWithDetails(master, item), deviceZone)
                }
                else -> parseCalendarChange(item, deviceZone)
            }
        }
    return ParsedItems(changes, needsFullSync = masters.isNotEmpty() || orphanOccurrence)
}

private fun occurrenceWithDetails(
    master: JSONObject,
    occurrence: JSONObject,
): JSONObject =
    JSONObject(master.toString()).apply {
        put("id", occurrence.str("id"))
        put("type", "occurrence")
        put("start", occurrence.opt("start"))
        put("end", occurrence.opt("end"))
    }

/** Full sync: the calendar must hold exactly [events]. Duplicate rows for one id are removed. */
fun planFullSync(
    existing: List<ExistingRow>,
    events: List<DeviceEvent>,
): SyncPlan {
    val wanted = events.associateBy { it.syncId }
    val kept = mutableMapOf<String, Long>()
    val deletes = mutableListOf<Long>()
    for (row in existing) {
        if (row.syncId in wanted && row.syncId !in kept) kept[row.syncId] = row.rowId else deletes += row.rowId
    }
    val inserts = wanted.values.filter { it.syncId !in kept }
    val updates = wanted.values.mapNotNull { event -> kept[event.syncId]?.let { it to event } }
    return SyncPlan(inserts, updates, deletes)
}

/** Delta sync: apply only [changes]. When an id appears twice, the last change wins. */
fun planDelta(
    existing: List<ExistingRow>,
    changes: List<CalendarChange>,
): SyncPlan {
    val rowsById = existing.groupBy({ it.syncId }, { it.rowId })
    val latest = LinkedHashMap<String, CalendarChange>()
    for (change in changes) {
        latest.remove(change.syncId)
        latest[change.syncId] = change
    }
    val inserts = mutableListOf<DeviceEvent>()
    val updates = mutableListOf<Pair<Long, DeviceEvent>>()
    val deletes = mutableListOf<Long>()
    for (change in latest.values) {
        val rows = rowsById[change.syncId].orEmpty()
        when (change) {
            is CalendarChange.Remove -> deletes += rows
            is CalendarChange.Upsert -> {
                if (rows.isEmpty()) {
                    inserts += change.event
                } else {
                    updates += rows.first() to change.event
                    deletes += rows.drop(1)
                }
            }
        }
    }
    return SyncPlan(inserts, updates, deletes)
}

// We ask Graph for UTC, so `dateTime` has no offset. Any other zone it names is still honoured.
private fun parseGraphTime(json: JSONObject?): Instant? {
    val raw = json?.str("dateTime").orEmpty()
    if (raw.isEmpty()) return null
    val zone =
        runCatching { ZoneId.of(json?.str("timeZone").orEmpty().ifEmpty { "UTC" }) }
            .getOrDefault(ZoneOffset.UTC)
    return runCatching { LocalDateTime.parse(raw.removeSuffix("Z")).atZone(zone).toInstant() }.getOrNull()
}

// Android wants all-day events at UTC midnight. Graph sends local midnight converted to UTC
// (23:00 the day before in Paris). Rounding alone fails past UTC+12, so the device zone comes first.
private fun allDayUtcMidnight(
    instant: Instant,
    deviceZone: ZoneId,
): Instant {
    val local = instant.atZone(deviceZone)
    if (local.toLocalTime() == LocalTime.MIDNIGHT) return local.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()
    return instant.plus(Duration.ofHours(12)).truncatedTo(ChronoUnit.DAYS)
}
