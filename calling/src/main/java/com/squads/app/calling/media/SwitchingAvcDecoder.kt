package com.squads.app.calling.media

import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val DRAIN_MS = 60L
private const val CLOSE_MS = 300L

/** One instance per incoming AVC stream. WebRTC serializes decode and release on its decoder thread. */
internal class SwitchingAvcDecoder(
    private val supports: (Int, Int) -> Boolean,
    private val create: (Boolean) -> VideoDecoder?,
    private val now: () -> Long,
    private val report: (String?) -> Unit,
    private val onDrain: (Boolean) -> Unit = {},
    private val retire: (() -> Unit) -> Unit = { it() },
) : VideoDecoder {
    private val outputLock = ReentrantLock()
    private val outputArrived = outputLock.newCondition()
    private var lastSubmittedUs = -1L
    private var lastOutputUs = -1L

    // Only the current decoder may output. A retired one can still be closing on another thread.
    private var generation = 0
    private val defaultInfo = VideoDecoder.DecodeInfo(false, 0)
    private var settings: VideoDecoder.Settings? = null
    private var callback: VideoDecoder.Callback? = null
    private var decoder: VideoDecoder? = null
    private var hardware = false
    private var retryAt = 0L
    private var width = 0
    private var height = 0
    private var supported = false

    override fun getImplementationName() = "Squads AVC MediaCodec"

    override fun initDecode(
        settings: VideoDecoder.Settings,
        callback: VideoDecoder.Callback,
    ): VideoCodecStatus {
        release()
        this.settings = settings
        this.callback = callback
        retryAt = 0L
        // The initial settings can be a placeholder (320x180). Wait for the actual keyframe.
        return VideoCodecStatus.OK
    }

    override fun decode(
        frame: EncodedImage?,
        info: VideoDecoder.DecodeInfo?,
    ): VideoCodecStatus {
        // Native WebRTC passes null DecodeInfo through JNI. A Kotlin parameter check here aborts the process.
        if (frame == null) return VideoCodecStatus.ERR_PARAMETER
        val config = settings ?: return VideoCodecStatus.UNINITIALIZED
        val key = frame.frameType == EncodedImage.FrameType.VideoFrameKey
        var resized = false
        if (frame.encodedWidth > 0 && frame.encodedHeight > 0) {
            // Left alone, WebRTC closes the codec first: it loses pictures and stops the video for 100 ms.
            resized = key && decoder != null && (frame.encodedWidth != width || frame.encodedHeight != height)
            if (resized) drain()
            updateSize(frame.encodedWidth, frame.encodedHeight)
        } else if (width == 0) {
            updateSize(config.width, config.height)
        }
        val wantHardware = supported && now() >= retryAt
        // Never feed a delta frame to a fresh decoder or to unsupported hardware.
        if (!key && (decoder == null || (hardware && !supported))) return VideoCodecStatus.ERROR
        if (key && (decoder == null || resized || hardware != wantHardware)) {
            val closed = retireDecoder()
            if (wantHardware && !open(true, config)) {
                // Some phones cannot run both codecs at once. Try again when the old one is closed.
                val reopened = closed?.await(CLOSE_MS, TimeUnit.MILLISECONDS) == true && open(true, config)
                if (!reopened) retryAt = now() + 15_000
            }
            if (decoder == null && !open(false, config)) return VideoCodecStatus.ERROR
        }
        val position = frame.buffer.position()
        val limit = frame.buffer.limit()
        val status = submit(frame, info ?: defaultInfo)
        if (!hardware || status.number >= 0) return status
        // A driver can reject a nominally supported format. Retry the same keyframe on software.
        retryAt = now() + 15_000
        closeDecoder()
        if (!key || !open(false, config)) return VideoCodecStatus.ERROR
        frame.buffer.limit(limit).position(position)
        return submit(frame, info ?: defaultInfo)
    }

    private fun updateSize(
        w: Int,
        h: Int,
    ) {
        if (width == w && height == h) return
        width = w
        height = h
        supported = w > 0 && h > 0 && runCatching { supports(w, h) }.getOrDefault(false)
    }

    private fun submit(
        frame: EncodedImage,
        info: VideoDecoder.DecodeInfo,
    ): VideoCodecStatus {
        val status =
            try {
                decoder?.decode(frame, info) ?: VideoCodecStatus.UNINITIALIZED
            } catch (_: RuntimeException) {
                VideoCodecStatus.ERROR
            }
        if (status == VideoCodecStatus.OK) outputLock.withLock { lastSubmittedUs = frame.captureTimeNs / 1000 }
        return status
    }

    private fun drain() {
        val done =
            outputLock.withLock {
                var left = TimeUnit.MILLISECONDS.toNanos(DRAIN_MS)
                while (lastOutputUs < lastSubmittedUs && left > 0) left = outputArrived.awaitNanos(left)
                lastOutputUs >= lastSubmittedUs
            }
        onDrain(done)
    }

    private fun open(
        hw: Boolean,
        config: VideoDecoder.Settings,
    ): Boolean {
        val output = callback ?: return false
        val next = runCatching { create(hw) }.getOrNull() ?: return false
        var first = true
        var mine = 0
        outputLock.withLock {
            mine = ++generation
            lastSubmittedUs = -1L
            lastOutputUs = -1L
        }
        val status =
            runCatching {
                next.initDecode(VideoDecoder.Settings(config.numberOfCores, width, height)) { frame, time, qp ->
                    outputLock.withLock {
                        if (generation != mine) return@initDecode
                        if (first) {
                            first = false
                            report(if (hw) "HW" else "SW")
                        }
                        output.onDecodedFrame(frame, time, qp)
                        lastOutputUs = maxOf(lastOutputUs, frame.timestampNs / 1000)
                        outputArrived.signalAll()
                    }
                }
            }.getOrNull()
        if (status != VideoCodecStatus.OK) {
            try {
                next.release()
            } catch (_: RuntimeException) {
                // The codec may already have torn itself down after a failed configuration.
            }
            return false
        }
        decoder = next
        hardware = hw
        return true
    }

    private fun retireDecoder(): CountDownLatch? {
        val old = decoder ?: return null
        val closed = CountDownLatch(1)
        decoder = null
        outputLock.withLock { generation++ }
        report(null)
        retire {
            runCatching { old.release() }
            closed.countDown()
        }
        return closed
    }

    private fun closeDecoder(): VideoCodecStatus {
        val old = decoder ?: return VideoCodecStatus.OK
        decoder = null
        outputLock.withLock { generation++ }
        val result = runCatching { old.release() }.getOrDefault(VideoCodecStatus.ERROR)
        report(null)
        return result
    }

    override fun release(): VideoCodecStatus {
        settings = null
        callback = null
        width = 0
        height = 0
        supported = false
        return closeDecoder()
    }
}
