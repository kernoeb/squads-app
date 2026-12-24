package com.squads.app.calling.media

import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder

/** One instance per incoming AVC stream. WebRTC serializes decode and release on its decoder thread. */
internal class SwitchingAvcDecoder(
    private val supports: (Int, Int) -> Boolean,
    private val create: (Boolean) -> VideoDecoder?,
    private val now: () -> Long,
    private val report: (String?) -> Unit,
) : VideoDecoder {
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
        if (frame.encodedWidth > 0 && frame.encodedHeight > 0) {
            updateSize(frame.encodedWidth, frame.encodedHeight)
        } else if (width == 0) {
            updateSize(config.width, config.height)
        }
        val wantHardware = supported && now() >= retryAt
        // Never feed a delta frame to a fresh decoder or to unsupported hardware.
        if (!key && (decoder == null || (hardware && !supported))) return VideoCodecStatus.ERROR
        if (key && (decoder == null || hardware != wantHardware)) {
            closeDecoder()
            if (wantHardware && !open(true, config)) retryAt = now() + 15_000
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
    ): VideoCodecStatus =
        try {
            decoder?.decode(frame, info) ?: VideoCodecStatus.UNINITIALIZED
        } catch (_: RuntimeException) {
            VideoCodecStatus.ERROR
        }

    private fun open(
        hw: Boolean,
        config: VideoDecoder.Settings,
    ): Boolean {
        val output = callback ?: return false
        val next = runCatching { create(hw) }.getOrNull() ?: return false
        var first = true
        val status =
            runCatching {
                next.initDecode(VideoDecoder.Settings(config.numberOfCores, width, height)) { frame, time, qp ->
                    if (first) {
                        first = false
                        report(if (hw) "HW" else "SW")
                    }
                    output.onDecodedFrame(frame, time, qp)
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

    private fun closeDecoder(): VideoCodecStatus {
        val old = decoder ?: return VideoCodecStatus.OK
        decoder = null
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
