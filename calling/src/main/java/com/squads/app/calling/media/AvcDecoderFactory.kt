package com.squads.app.calling.media

import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.HardwareVideoDecoderFactory
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoDecoder
import org.webrtc.VideoDecoderFactory
import org.webrtc.platformDecoderFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

internal class AvcDecoderFactory(
    private val egl: EglBase.Context,
) : VideoDecoderFactory {
    private val standard = DefaultVideoDecoderFactory(egl)
    private val software = platformDecoderFactory(egl)
    private val modes = ConcurrentHashMap<Any, String>()

    val activeModes: String?
        get() =
            modes.values
                .toSortedSet()
                .joinToString("+")
                .ifBlank { null }

    override fun getSupportedCodecs(): Array<VideoCodecInfo> = standard.supportedCodecs

    override fun createDecoder(info: VideoCodecInfo): VideoDecoder? {
        if (!info.name.equals("H264", ignoreCase = true)) return standard.createDecoder(info)
        // Capture the actual candidate selected by WebRTC, including vendor-specific limits.
        var selected: MediaCodecInfo? = null
        val factory =
            HardwareVideoDecoderFactory(egl) { candidate ->
                selected = candidate
                true
            }
        val first = factory.createDecoder(info) ?: return standard.createDecoder(info)
        val codec = selected ?: return standard.createDecoder(info)
        val caps =
            runCatching { codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }.getOrNull()
                ?: return standard.createDecoder(info)
        // Keep WebRTC's native fallback on devices without a platform software AVC decoder.
        var initialSoftware: VideoDecoder? = software.createDecoder(info) ?: return standard.createDecoder(info)
        val hardware = HardwareVideoDecoderFactory(egl) { it.name == codec.name }
        val token = Any()
        var initial: VideoDecoder? = first
        return SwitchingAvcDecoder(
            supports = { w, h -> caps.isSizeSupported(w, h) },
            create = { hw ->
                if (hw) {
                    initial?.also { initial = null } ?: hardware.createDecoder(info)
                } else {
                    initialSoftware?.also { initialSoftware = null } ?: software.createDecoder(info)
                }
            },
            now = SystemClock::elapsedRealtime,
            report = { mode ->
                if (mode == null) {
                    modes.remove(token)
                } else {
                    modes[token] = mode
                    Log.i("WebRtcCall", "AVC output: $mode")
                }
            },
            onDrain = { done -> Log.d("WebRtcCall", "Quality change: all pictures shown=$done") },
            retire = { close -> thread(name = "AvcRelease") { close() } },
        )
    }
}
