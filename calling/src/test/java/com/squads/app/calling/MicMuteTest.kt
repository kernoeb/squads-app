package com.squads.app.calling

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MicMuteTest {
    private val mute = MicMute()

    @Test
    fun `a headset unmute keeps a mute made in the app`() {
        assertTrue(mute.toggleLocal())
        assertTrue(mute.setSystem(muted = true, onHold = false))
        assertTrue(mute.setSystem(muted = false, onHold = false))
    }

    @Test
    fun `the app can unmute after a headset mute`() {
        assertTrue(mute.setSystem(muted = true, onHold = false))
        assertFalse(mute.toggleLocal())
    }

    @Test
    fun `one tap unmutes when both the app and the headset muted`() {
        mute.toggleLocal()
        mute.setSystem(muted = true, onHold = false)
        assertFalse(mute.toggleLocal())
    }

    @Test
    fun `a call on hold stays muted until the hold ends`() {
        assertTrue(mute.setSystem(muted = false, onHold = true))
        assertTrue(mute.toggleLocal())
        assertFalse(mute.setSystem(muted = false, onHold = false))
    }
}
