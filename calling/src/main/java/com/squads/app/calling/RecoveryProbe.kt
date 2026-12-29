package com.squads.app.calling

internal enum class RecoveryResult { WAIT, RESUMED, STALLED, UNKNOWN }

internal enum class FailedRestart { REJOIN, RETRY_ONLINE, ASK_USER }

/** Only a meeting can be rejoined, and only once without a network change in between. */
internal fun afterFailedRestart(
    inMeeting: Boolean,
    online: Boolean,
    canRejoin: Boolean,
): FailedRestart =
    when {
        !inMeeting -> FailedRestart.ASK_USER
        !online -> FailedRestart.RETRY_ONLINE
        canRejoin -> FailedRestart.REJOIN
        else -> FailedRestart.ASK_USER
    }

/** Only a previously decoding, still subscribed camera justifies a disruptive rejoin. */
internal class RecoveryProbe(
    private var audio: Long,
    private var frames: Map<String, Long>,
    share: String?,
) {
    private val cameras = frames.filter { (mid, count) -> mid != share && count > 0 }.keys
    private var started: Long? = null

    // ICE has already waited several seconds for consent before reporting disconnection.
    fun stalledOnNewNetwork(
        original: Long?,
        current: Long?,
        packets: Long,
        decoded: Map<String, Long>,
        subscribed: Set<String>,
    ): Boolean =
        original != null &&
            current != null &&
            original != current &&
            packets <= audio &&
            decoded.none { (mid, count) -> count > (frames[mid] ?: 0) } &&
            (audio > 0 || cameras.any { it in subscribed })

    fun sample(
        now: Long,
        packets: Long,
        decoded: Map<String, Long>,
        subscribed: Set<String>,
    ): RecoveryResult {
        val since = started ?: now.also { started = it }
        val progress = packets > audio || decoded.any { (mid, count) -> count > (frames[mid] ?: 0) }
        audio = packets
        frames = decoded
        return when {
            progress -> RecoveryResult.RESUMED
            now - since < 15000 -> RecoveryResult.WAIT
            cameras.any { it in subscribed } -> RecoveryResult.STALLED
            else -> RecoveryResult.UNKNOWN
        }
    }
}
