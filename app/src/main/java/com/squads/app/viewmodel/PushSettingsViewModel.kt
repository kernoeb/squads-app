package com.squads.app.viewmodel

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import com.squads.app.data.TrouterClient
import com.squads.app.data.push.PushSettings
import com.squads.app.data.push.TrouterPushService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class PushSettingsViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val pushSettings: PushSettings,
        private val trouterClient: TrouterClient,
    ) : ViewModel() {
        val enabled: StateFlow<Boolean> = pushSettings.enabled
        val isConnected: StateFlow<Boolean> = trouterClient.isConnected

        fun hasNotificationPermission(): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED

        fun isIgnoringBatteryOptimizations(): Boolean {
            val pm = context.getSystemService(PowerManager::class.java) ?: return true
            return pm.isIgnoringBatteryOptimizations(context.packageName)
        }

        fun enable() {
            pushSettings.setEnabled(true)
            TrouterPushService.start(context)
        }

        fun disable() {
            pushSettings.setEnabled(false)
            TrouterPushService.stop(context)
        }
    }
