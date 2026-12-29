package com.squads.app.calling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecoveryProbeTest {
    private val frames = mapOf("2" to 20L)
    private val probe = RecoveryProbe(50, frames, "3")

    @Test fun `missing tracks after restart trigger fallback only after grace period`() {
        assertEquals(RecoveryResult.WAIT, probe.sample(1, 0, emptyMap(), frames.keys))
        assertEquals(RecoveryResult.WAIT, probe.sample(15000, 0, emptyMap(), frames.keys))
        assertEquals(RecoveryResult.STALLED, probe.sample(15001, 0, emptyMap(), frames.keys))
    }

    @Test fun `audio can resume with reset counters`() {
        probe.sample(0, 0, emptyMap(), frames.keys)
        assertEquals(RecoveryResult.RESUMED, probe.sample(3000, 3, emptyMap(), frames.keys))
    }

    @Test fun `static share or departed camera cannot trigger rejoin`() {
        for (check in listOf(probe, RecoveryProbe(50, frames, "2"))) {
            val subscribed = if (check === probe) emptySet() else frames.keys
            check.sample(0, 50, frames, subscribed)
            assertEquals(RecoveryResult.UNKNOWN, check.sample(18000, 50, frames, subscribed))
        }
    }

    @Test fun `fast rejoin requires a different validated network and stalled media`() {
        assertTrue(probe.stalledOnNewNetwork(1, 2, 50, frames, frames.keys))
        assertFalse(probe.stalledOnNewNetwork(1, 1, 50, frames, frames.keys))
        assertFalse(probe.stalledOnNewNetwork(1, null, 50, frames, frames.keys))
        assertFalse(probe.stalledOnNewNetwork(1, 2, 51, frames, frames.keys))
        assertFalse(probe.stalledOnNewNetwork(1, 2, 50, mapOf("2" to 21L), frames.keys))
    }

    @Test fun `a failed restart rejoins a meeting once and never asks while offline`() {
        assertEquals(FailedRestart.REJOIN, afterFailedRestart(inMeeting = true, online = true, canRejoin = true))
        assertEquals(FailedRestart.ASK_USER, afterFailedRestart(inMeeting = true, online = true, canRejoin = false))
        assertEquals(FailedRestart.RETRY_ONLINE, afterFailedRestart(inMeeting = true, online = false, canRejoin = false))
        assertEquals(FailedRestart.ASK_USER, afterFailedRestart(inMeeting = false, online = true, canRejoin = true))
    }

    @Test fun `audio alone can confirm a previous stream but silence without history cannot`() {
        assertTrue(RecoveryProbe(5, emptyMap(), null).stalledOnNewNetwork(1, 2, 5, emptyMap(), emptySet()))
        assertFalse(RecoveryProbe(0, emptyMap(), null).stalledOnNewNetwork(1, 2, 0, emptyMap(), emptySet()))
    }
}
