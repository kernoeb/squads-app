package com.squads.app.calling.service

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import com.squads.app.calling.CallPhase
import com.squads.app.calling.CallUiState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

        internal fun follow(state: StateFlow<CallUiState>) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
            (context as Application).registerActivityLifecycleCallbacks(
                object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(
                        activity: Activity,
                        savedInstanceState: Bundle?,
                    ) {
                        this@LockScreenCalls.activity = activity
                        // Not left to the flow: the lock screen decides before the first frame.
                        show(state.value.showsOnLockScreen())
                    }

                    override fun onActivityStarted(activity: Activity) {
                        this@LockScreenCalls.activity = activity
                        show(state.value.showsOnLockScreen())
                    }

                    override fun onActivityDestroyed(activity: Activity) {
                        if (this@LockScreenCalls.activity === activity) this@LockScreenCalls.activity = null
                    }

                    override fun onActivityResumed(activity: Activity) = Unit

                    override fun onActivityPaused(activity: Activity) = Unit

                    override fun onActivityStopped(activity: Activity) = Unit

                    override fun onActivitySaveInstanceState(
                        activity: Activity,
                        outState: Bundle,
                    ) = Unit
                },
            )
            scope.launch {
                state.map { it.showsOnLockScreen() }.distinctUntilChanged().collect(::show)
            }
        }

        private fun show(visible: Boolean) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return
            activity?.setShowWhenLocked(visible)
            activity?.setTurnScreenOn(visible)
        }
    }

/** A minimized or finished call no longer covers the chats, so the lock screen must. */
internal fun CallUiState.showsOnLockScreen(): Boolean = isIncoming && !isMinimized && phase !is CallPhase.Ended && phase !is CallPhase.Idle
