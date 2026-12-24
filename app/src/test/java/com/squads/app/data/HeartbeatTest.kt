package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HeartbeatTest {
    @Test fun `idle transport is probed sooner even in background`() {
        assertEquals(45000L, heartbeatDelay(true, 44999))
        assertEquals(25000L, heartbeatDelay(false, 100))
        assertEquals(15000L, heartbeatDelay(true, 45000))
        assertEquals(15000L, heartbeatDelay(false, 90000))
        assertEquals(40000L, heartbeatDelay(true, 60000))
        assertEquals(40000L, heartbeatDelay(true, 3600000))
    }
}
