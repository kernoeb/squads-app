package com.squads.app.calling.service

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import androidx.core.content.ContextCompat
import com.squads.app.calling.CallPhase
import com.squads.app.calling.CallUiState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Shows an incoming call over the lock screen, and nothing else of the app. */
class LockScreenCalls
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private var activity: Activity? = null
        private val _hidesApp = MutableStateFlow(false)

        /** True from the moment a call shows on a locked phone until the phone is unlocked. */
        val hidesApp: StateFlow<Boolean> = _hidesApp

        internal fun follow(state: StateFlow<CallUiState>) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return

            fun refresh() = show(state.value.showsOnLockScreen())

            fun seen(current: Activity) {
                activity = current
                // Not left to the flow: this must be decided before the first frame.
                refresh()
            }
            (context as Application).registerActivityLifecycleCallbacks(
                object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(
                        activity: Activity,
                        savedInstanceState: Bundle?,
                    ) = seen(activity)

                    override fun onActivityStarted(activity: Activity) = seen(activity)

                    override fun onActivityResumed(activity: Activity) = seen(activity)

                    override fun onActivityDestroyed(activity: Activity) {
                        if (this@LockScreenCalls.activity === activity) this@LockScreenCalls.activity = null
                    }

                    override fun onActivityPaused(activity: Activity) = Unit

                    override fun onActivityStopped(activity: Activity) = Unit

                    override fun onActivitySaveInstanceState(
                        activity: Activity,
                        outState: Bundle,
                    ) = Unit
                },
            )
            ContextCompat.registerReceiver(
                context,
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) = refresh()
                },
                IntentFilter(Intent.ACTION_USER_PRESENT),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            scope.launch {
                state.map { it.showsOnLockScreen() }.distinctUntilChanged().collect(::show)
            }
        }

        private fun show(visible: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
            val locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
            _hidesApp.value = locked && (visible || _hidesApp.value)
            activity?.setShowWhenLocked(visible)
            activity?.setTurnScreenOn(visible)
        }
    }

/** A minimized or finished call no longer covers the chats, so the lock screen must. */
internal fun CallUiState.showsOnLockScreen(): Boolean = isIncoming && !isMinimized && phase !is CallPhase.Ended && phase !is CallPhase.Idle
