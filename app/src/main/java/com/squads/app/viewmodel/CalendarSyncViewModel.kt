package com.squads.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.squads.app.data.calendar.CalendarSyncScheduler
import com.squads.app.data.calendar.DeviceCalendarSync
import com.squads.app.data.calendar.SyncSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CalendarSyncViewModel
    @Inject
    constructor(
        settings: SyncSettings,
        private val scheduler: CalendarSyncScheduler,
        private val deviceCalendar: DeviceCalendarSync,
    ) : ViewModel() {
        val enabled: StateFlow<Boolean> = settings.enabled
        val lastSyncAt: StateFlow<Long?> = settings.lastSyncAt
        val lastError: StateFlow<String?> = settings.lastError

        fun hasPermission(): Boolean = deviceCalendar.hasPermission()

        fun enable() = scheduler.enable()

        fun disable() {
            viewModelScope.launch { scheduler.disable() }
        }
    }
