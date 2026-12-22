package com.squads.app.data.push

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PushSettings
    @Inject
    constructor(
        @param:ApplicationContext context: Context,
    ) {
        private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
        val enabled: StateFlow<Boolean> = _enabled

        fun setEnabled(value: Boolean) {
            prefs.edit { putBoolean(KEY_ENABLED, value) }
            _enabled.value = value
        }

        private companion object {
            const val PREFS_NAME = "squads_push_settings"
            const val KEY_ENABLED = "push_service_enabled"
        }
    }
