package com.squads.app.data.calendar

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SyncSettings
    @Inject
    constructor(
        @param:ApplicationContext context: Context,
    ) {
        private val prefs = context.getSharedPreferences("squads_calendar_sync", Context.MODE_PRIVATE)

        private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
        val enabled: StateFlow<Boolean> = _enabled

        private val _lastSyncAt = MutableStateFlow(prefs.getLong(KEY_LAST_SYNC, 0L).takeIf { it > 0 })
        val lastSyncAt: StateFlow<Long?> = _lastSyncAt

        private val _lastError = MutableStateFlow(prefs.getString(KEY_LAST_ERROR, null))
        val lastError: StateFlow<String?> = _lastError

        val deltaLink: String? get() = prefs.getString(KEY_DELTA_LINK, null)

        val lastFullSyncAt: Long get() = prefs.getLong(KEY_LAST_FULL_SYNC, 0L)

        fun setEnabled(value: Boolean) {
            prefs.edit { putBoolean(KEY_ENABLED, value) }
            _enabled.value = value
        }

        fun onSynced(
            deltaLink: String,
            fullSync: Boolean,
            now: Long = System.currentTimeMillis(),
        ) {
            prefs.edit {
                putString(KEY_DELTA_LINK, deltaLink)
                putLong(KEY_LAST_SYNC, now)
                if (fullSync) putLong(KEY_LAST_FULL_SYNC, now)
                remove(KEY_LAST_ERROR)
            }
            _lastSyncAt.value = now
            _lastError.value = null
        }

        fun onError(message: String) {
            // A sync that fails after the switch is turned off must not show its error on the next enable.
            if (!_enabled.value) return
            prefs.edit { putString(KEY_LAST_ERROR, message) }
            _lastError.value = message
        }

        fun clear() {
            prefs.edit { clear() }
            _enabled.value = false
            _lastSyncAt.value = null
            _lastError.value = null
        }

        private companion object {
            const val KEY_ENABLED = "enabled"
            const val KEY_DELTA_LINK = "delta_link"
            const val KEY_LAST_SYNC = "last_sync"
            const val KEY_LAST_FULL_SYNC = "last_full_sync"
            const val KEY_LAST_ERROR = "last_error"
        }
    }
