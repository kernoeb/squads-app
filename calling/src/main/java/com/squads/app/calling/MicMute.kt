package com.squads.app.calling

/** A headset unmute must never clear a separate mute requested in the app. */
internal class MicMute {
    private var local = false
    private var system = false

    fun toggleLocal(): Boolean {
        if (!system) local = !local
        return local || system
    }

    fun setSystem(value: Boolean): Boolean {
        system = value
        return local || system
    }

    fun reset() {
        system = false
        local = false
    }
}
