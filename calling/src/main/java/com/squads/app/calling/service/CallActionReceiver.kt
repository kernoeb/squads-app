package com.squads.app.calling.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.squads.app.calling.CallEngine
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class CallActionReceiver : BroadcastReceiver() {
    @Inject lateinit var callEngine: CallEngine

    override fun onReceive(
        context: Context,
        intent: Intent?,
    ) {
        when (intent?.action) {
            CallNotificationManager.ACTION_ANSWER -> callEngine.acceptIncoming()
            CallNotificationManager.ACTION_DECLINE -> callEngine.declineIncoming()
            else -> callEngine.applyNotificationAction(intent?.data?.schemeSpecificPart, intent?.action)
        }
    }
}
