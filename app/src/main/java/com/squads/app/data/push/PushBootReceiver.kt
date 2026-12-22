package com.squads.app.data.push

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.squads.app.auth.AuthManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class PushBootReceiver : BroadcastReceiver() {
    @Inject lateinit var authManager: AuthManager

    @Inject lateinit var pushSettings: PushSettings

    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != TrouterPushService.ACTION_RESTART_PUSH_SERVICE
        ) {
            return
        }
        if (pushSettings.enabled.value && authManager.isAuthenticated.value && !authManager.isDemoMode) {
            TrouterPushService.start(context.applicationContext)
        }
    }
}
