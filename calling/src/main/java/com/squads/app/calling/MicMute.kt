package com.squads.app.calling

/** A headset unmute must never clear a separate mute requested in the app. */
internal class MicMute {
    private var local = false
    private var headset = false

    /** Android put the call on hold for another one. Unmuting now would send that call to Teams. */
    var held = false
        private set

    fun toggleLocal(): Boolean {
        if (held) return true
        // An unmute in the app is the user's choice, so it also clears a headset mute.
        local = !(local || headset)
        headset = false
        return local
    }

    fun setSystem(
        muted: Boolean,
        onHold: Boolean,
    ): Boolean {
        headset = muted
        held = onHold
        return local || headset || held
    }

    fun reset() {
        headset = false
        held = false
        local = false
    }
}
