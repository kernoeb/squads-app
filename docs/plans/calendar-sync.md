# Plan: sync the calendar to the Android system calendar

Issue: #18

The code follows this plan. Where it differs, this page describes the code.

## Summary

An optional setting, off by default, copies your Microsoft 365 events into a read-only Android calendar. Any calendar app, widget or watch can then show them. A background job keeps the copy up to date.

## How it works for the user

1. You turn on "Sync to device calendar" in Profile. Android asks for the calendar permissions.
2. Squads creates a local calendar, named "Squads", or "Squads Dev" in a debug build. It belongs to a local account, so you do not need an Android account or a sign-in.
3. Squads syncs:
   - every 15 minutes while you have a network connection
   - at once when you open the app
4. Turning the setting off, signing out or the session expiring stops the sync and deletes the calendar.

The calendar is read-only. Edits made in another calendar app would never reach Exchange, so we block them rather than lose them without telling you.

Squads keeps its "almost no permissions" promise: it asks for calendar access only when you turn the setting on.

## How fresh the events are

The job runs every 15 minutes, the shortest period WorkManager allows. To keep this cheap on battery and data, it uses Graph's delta query (`calendarView/delta`). Graph then returns only what changed since the last sync, often nothing.

Limits:
- when the phone is idle with the screen off, Android Doze delays background jobs until its maintenance windows, which can be an hour apart or more
- even outside Doze, Android can hold a ready job for up to 31 minutes to run it with others: on Android 16, we saw a job wait after all its constraints were met
- instant updates would need Graph webhooks, and webhooks need a server, which Squads does not have

## Changes in the code

### Manifest and dependencies

- add `READ_CALENDAR` and `WRITE_CALENDAR`, requested at runtime only when the setting is turned on
- add `androidx.work:work-runtime-ktx` and `androidx.hilt:hilt-work`
- `SquadsApplication` implements `Configuration.Provider` with a `HiltWorkerFactory`, and the manifest removes the default WorkManager initialiser

### `CalendarApi`

Add `getEventChanges(deltaLink)` next to `getEvents()`, so the calendar screen does not change. It:
- calls `calendarView/delta` with a window of 7 days back and 28 days ahead, or follows the stored `deltaLink`
- follows `@odata.nextLink` until it gets a new `@odata.deltaLink`
- returns changed events and removed ids (`@removed`)
- sends `Prefer: outlook.timezone="UTC"` and keeps times as `Instant`

The delta link keeps the window of the first request. The worker starts a fresh full sync once a day, so the window moves forward. It also starts one when Graph says the link has expired.

All-day events need care. `parseTimestamp` converts times to local time, which is right for the screen. `CalendarContract` needs all-day events at UTC midnight with the time zone set to UTC.

### New `DeviceCalendarSync`

All `CalendarContract` code in one class:
- `ensureCalendar()` finds or creates the calendar with `ACCOUNT_TYPE_LOCAL` and `CAL_ACCESS_READ`
- `apply(calendarId, plan)` inserts, updates or deletes rows by `_SYNC_ID` (the Graph event id) through the sync adapter URI (`CALLER_IS_SYNCADAPTER`), in batches of about 200 operations
- the plan comes from `planDelta` for a delta sync, or from `planFullSync` for a full sync, which also deletes rows Graph no longer returns
- `deleteCalendar()`

Graph already splits recurring meetings into single occurrences, so each one is a plain event and we need no recurrence rules. The delta response also has 2 traps, seen on a real mailbox:
- it sends each series master, dated at the start of the series, so we never write it as an event
- it sends a plain occurrence with only its id and times, so the occurrence takes its title, place and reminder from its master

When a series changes, the sync runs a full sync, because a later delta may not send the master again. If an occurrence still comes without its master, it is kept with its own times and "(No subject)": an untitled meeting is better than a missing one. Cancelled events are deleted. The join URL goes in the description, so calendar apps show it.

Each event also gets the Outlook reminder (`isReminderOn` and `reminderMinutesBeforeStart`) as a row in `Reminders`, so the calendar app alerts you at the same time as Outlook.

The calendar account name is a fixed string per build, "Squads" or "Squads Dev", from `calendar_account_name`. Each build then has its own calendar and never deletes the other one. Google Calendar shows this name under Settings > Manage accounts > Non-Google accounts, where the user must turn the calendar on: it is off by default. The Profile screen says so once sync is on.

### New `CalendarSyncWorker`

A `@HiltWorker` `CoroutineWorker`, scheduled as unique periodic work every 15 minutes with a network constraint. It:
- returns at once if the setting is off, there is no session or demo mode is on
- runs a delta sync, or a full sync when there is no delta link, the last full sync is over a day old, or the calendar was deleted outside Squads
- returns `Result.retry()` on a network error
- stops the work when the session is lost

The app also starts a one-time run of the same worker when it comes to the foreground.

To check: the worker starts with no UI. `TeamsApiClient` starts active and `AuthManager` reads the refresh token from `SharedPreferences`, so token refresh should work. We confirm this on a device with the app killed.

### Settings and Profile screen

- `SyncSettings`, backed by `SharedPreferences` like `RegionConfig`, stores the switch, the `deltaLink` and the time of the last full sync
- Profile shows the switch, one line that explains it, the time of the last sync, and an error if the permission was refused

### Logout and session expiry

`AuthViewModel.clearStoredData()` cancels the work, deletes the calendar and clears `SyncSettings`. Without this, work events would stay in the system calendar after logout, while the app already wipes its own data.

One limit: Android needs the calendar permission to delete the calendar. If the user removes the permission while sync is on, logout cannot delete it, and the events stay until the user deletes the calendar or gives the permission back.

## Tests

- unit tests for the change logic: insert, update, delete, cancelled events, and all-day events in UTC, written as pure functions with no `ContentResolver`
- an instrumented test: create the calendar, sync twice, check the rows, delete the calendar
- a manual test on a device: turn the setting on, check the events in another calendar app, kill the app, force the job with `adb shell cmd jobscheduler run`, sign out and check that the calendar is gone
- demo mode never syncs, so the Maestro flows stay the same

## Choices made

- window: 7 days back, 28 days ahead
- period: 15 minutes, with no setting for it, to keep the screen simple
- only a calendar worker for now; WorkManager is set up so a notification worker can sit next to it later, without tying this feature to work that does not exist yet
