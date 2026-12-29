package com.squads.app.calling.media

internal enum class VideoProfile(
    val width: Int,
    val height: Int,
    val fps: Int,
) {
    LOW(426, 240, 12),
    MEDIUM(854, 480, 20),
    HIGH(1280, 720, 30),
}

/** Lower the ceiling after two bad samples. Restore one level at a time after four stable samples. */
internal class AdaptiveVideo {
    private var current = VideoProfile.HIGH
    private var candidate = current
    private var count = 0

    fun sample(quality: CallQuality): VideoProfile? {
        val target =
            when (quality) {
                CallQuality.UNKNOWN -> current
                CallQuality.POOR -> VideoProfile.LOW
                CallQuality.FAIR -> VideoProfile.MEDIUM
                CallQuality.GOOD -> VideoProfile.HIGH
            }
        if (target != candidate || target == current) count = 0
        candidate = target
        if (target == current) return null
        val down = target < current
        if (++count < (if (down) 2 else 4)) return null
        count = 0
        current = if (down) target else VideoProfile.entries[current.ordinal + 1]
        return current
    }
}

// Leave bandwidth for audio. An absent WebRTC estimate must not force a downgrade.
internal fun cameraQuality(
    link: CallQuality,
    outgoingBps: Long?,
): CallQuality =
    when {
        outgoingBps == null || outgoingBps <= 0 || link == CallQuality.POOR -> link
        outgoingBps < 350_000 -> CallQuality.POOR
        outgoingBps < 850_000 -> CallQuality.FAIR
        else -> link
    }
