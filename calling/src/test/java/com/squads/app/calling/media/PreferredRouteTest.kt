package com.squads.app.calling.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PreferredRouteTest {
    private val phone = listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER)

    @Test
    fun `a headset wins over the speaker`() {
        assertEquals(AudioRoute.BLUETOOTH, preferredRoute(phone + AudioRoute.WIRED + AudioRoute.BLUETOOTH, true))
        assertEquals(AudioRoute.WIRED, preferredRoute(phone + AudioRoute.WIRED, true))
    }

    @Test
    fun `without a headset the call type decides`() {
        assertEquals(AudioRoute.SPEAKER, preferredRoute(phone, true))
        assertEquals(AudioRoute.EARPIECE, preferredRoute(phone, false))
    }
}
