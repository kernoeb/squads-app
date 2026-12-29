package com.squads.app.calling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaHealthTest {
    private val health = MediaHealth()
    private val streams = mapOf("2" to 123L, "6" to 456L)

    @Test fun `short disruption does not trigger negotiation`() {
        health.lost(1000, false)
        assertFalse(health.shouldRestart(4999))
        health.restored()
        assertFalse(health.shouldRestart(8000))
    }

    @Test fun `one attempt per outage including repeated failure callbacks`() {
        health.lost(1000, false)
        assertTrue(health.shouldRestart(5000))
        health.lost(6000, true)
        assertFalse(health.shouldRestart(60000))
        health.restored()
        health.lost(60001, true)
        assertTrue(health.shouldRestart(60001))
    }

    @Test fun `resubscribe only stalled stream with cooldown`() {
        val counts = mapOf("2" to 2L, "6" to 4L)
        assertTrue(health.stalled(0, streams, counts).isEmpty())
        assertEquals(setOf("6"), health.stalled(12000, streams, counts + ("2" to 9L)))
        assertTrue(health.stalled(24000, streams, counts + ("2" to 10L)).isEmpty())
        assertEquals(setOf("6"), health.stalled(42000, streams, counts + ("2" to 12L)))
    }

    @Test fun `source change or disconnect invalidates old samples`() {
        health.stalled(0, streams, emptyMap())
        assertTrue(health.stalled(15000, mapOf("2" to 999L), emptyMap()).isEmpty())
        health.lost(16000, false)
        assertTrue(health.stalled(40000, streams, emptyMap()).isEmpty())
        health.restored()
        assertTrue(health.stalled(41000, streams, emptyMap()).isEmpty())
    }

    @Test fun `screens without fresh packets and missing counters do not trigger recovery`() {
        health.stalled(0, streams, mapOf("6" to 1L), "6", mapOf("6" to 5L))
        assertTrue(health.stalled(15000, streams, mapOf("6" to 1L), "6", mapOf("6" to 5L)).isEmpty())
        assertTrue(health.stalled(18000, streams, mapOf("6" to 1L), "6", mapOf("6" to 6L)).isEmpty())
        assertEquals(setOf("6"), health.stalled(30000, streams, mapOf("6" to 1L), "6", mapOf("6" to 15L)))
    }

    @Test fun `headset cannot unmute a locally muted call`() {
        val mic = MicMute()
        assertTrue(mic.toggleLocal())
        assertTrue(mic.setSystem(true, onHold = false))
        assertTrue(mic.setSystem(false, onHold = false))
        assertFalse(mic.toggleLocal())
        assertTrue(mic.setSystem(true, onHold = false))
        assertFalse(mic.toggleLocal())
        mic.reset()
        assertFalse(mic.setSystem(false, onHold = false))
    }
}
