package com.squads.app.calling

import com.squads.app.calling.service.showsOnLockScreen
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LockScreenTest {
    private val ringing = CallUiState(CallPhase.IncomingRinging("A", "8:orgid:a", "", false), isIncoming = true)
    private val answered = ringing.copy(phase = CallPhase.Connected("A", 0L))

    @Test
    fun `only a full screen incoming call shows over the lock screen`() {
        val shown =
            listOf(
                ringing,
                answered,
                answered.copy(isMinimized = true),
                answered.copy(phase = CallPhase.Ended("A", "")),
                answered.copy(isIncoming = false),
                CallUiState(),
            ).map { it.showsOnLockScreen() }
        assertEquals(listOf(true, true, false, false, false, false), shown)
    }
}
