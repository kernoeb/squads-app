package com.squads.app.calling

/** One instance per call. Timestamps are elapsed realtime, independent of wall clock changes. */
internal class MediaHealth {
    private data class Sample(
        val source: Long,
        val frames: Long,
        val since: Long,
        val packets: Long,
    )

    private val samples = mutableMapOf<String, Sample>()
    private var disconnectedAt: Long? = null
    private var restartAt: Long? = null

    @Synchronized fun lost(
        now: Long,
        failed: Boolean,
    ) {
        if (disconnectedAt == null) disconnectedAt = if (failed) now - 4000 else now
    }

    @Synchronized fun restored() {
        disconnectedAt = null
        restartAt = null
        samples.clear()
    }

    @Synchronized fun shouldRestart(now: Long): Boolean {
        val lost = disconnectedAt ?: return false
        if (now - lost < 4000 || restartAt != null) return false
        restartAt = now
        return true
    }

    @Synchronized fun deferRestart() {
        restartAt = null
    }

    @Synchronized fun stalled(
        now: Long,
        sources: Map<String, Long>,
        decoded: Map<String, Long>,
        shareMid: String? = null,
        packets: Map<String, Long> = emptyMap(),
    ): Set<String> {
        samples.keys.retainAll(sources.keys)
        if (disconnectedAt != null) return emptySet()
        return sources.keys.filterTo(mutableSetOf()) { mid ->
            val count =
                decoded[mid] ?: run {
                    samples.remove(mid)
                    return@filterTo false
                }
            val received = packets[mid] ?: 0L
            val previous = samples[mid]
            val source = sources.getValue(mid)
            if (previous == null ||
                previous.source != source ||
                previous.frames != count ||
                (mid == shareMid && received <= previous.packets)
            ) {
                samples[mid] = Sample(source, count, now, received)
                false
            } else if (now - previous.since >= 12000) {
                // Wait at least another 30 seconds before retrying a motionless track.
                samples[mid] = previous.copy(since = now + 18000, packets = received)
                true
            } else {
                samples[mid] = previous.copy(packets = received)
                false
            }
        }
    }
}
