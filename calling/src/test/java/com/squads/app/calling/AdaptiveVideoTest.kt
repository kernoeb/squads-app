package com.squads.app.calling

import com.squads.app.calling.media.AdaptiveVideo
import com.squads.app.calling.media.CallQuality
import com.squads.app.calling.media.VideoProfile
import com.squads.app.calling.media.cameraQuality
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AdaptiveVideoTest {
    private val video = AdaptiveVideo()

    @Test fun `ignore spikes and interrupted samples`() {
        assertNull(video.sample(CallQuality.POOR))
        assertNull(video.sample(CallQuality.UNKNOWN))
        assertNull(video.sample(CallQuality.POOR))
        assertNull(video.sample(CallQuality.FAIR))
        assertEquals(VideoProfile.MEDIUM, video.sample(CallQuality.FAIR))
    }

    @Test fun `drop fast then recover one step at a time`() {
        assertNull(video.sample(CallQuality.POOR))
        assertEquals(VideoProfile.LOW, video.sample(CallQuality.POOR))
        for (profile in listOf(VideoProfile.MEDIUM, VideoProfile.HIGH)) {
            repeat(3) { assertNull(video.sample(CallQuality.GOOD)) }
            assertEquals(profile, video.sample(CallQuality.GOOD))
        }
        repeat(8) { assertNull(video.sample(CallQuality.GOOD)) }
    }

    @Test fun `outgoing bandwidth caps quality without overriding poor network conditions`() {
        assertEquals(CallQuality.GOOD, cameraQuality(CallQuality.GOOD, null))
        assertEquals(CallQuality.POOR, cameraQuality(CallQuality.GOOD, 300000))
        assertEquals(CallQuality.FAIR, cameraQuality(CallQuality.GOOD, 600000))
        assertEquals(CallQuality.POOR, cameraQuality(CallQuality.POOR, 2000000))
    }
}
