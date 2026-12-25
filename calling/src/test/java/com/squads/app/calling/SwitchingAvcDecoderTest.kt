package com.squads.app.calling

import com.squads.app.calling.media.SwitchingAvcDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import kotlin.concurrent.thread

private object JavaI420Stub : VideoFrame.Buffer {
    override fun getWidth() = 2

    override fun getHeight() = 2

    override fun toI420(): VideoFrame.I420Buffer? = null

    override fun retain() = Unit

    override fun release() = Unit

    override fun cropAndScale(
        cropX: Int,
        cropY: Int,
        cropWidth: Int,
        cropHeight: Int,
        scaleWidth: Int,
        scaleHeight: Int,
    ): VideoFrame.Buffer = this
}

class SwitchingAvcDecoderTest {
    private val events = mutableListOf<String>()
    private var clock = 0L
    private var failInit = false
    private var failDecode = false
    private var refuseHardware = 0
    private var outputDelayMs: Long? = null
    private val drains = mutableListOf<Boolean>()
    private var holdRetired = false
    private val retired = mutableListOf<() -> Unit>()
    private val shown = java.util.concurrent.CopyOnWriteArrayList<Long>()
    private val fakes = mutableListOf<Fake>()

    private inner class Fake(
        val hw: Boolean,
    ) : VideoDecoder {
        private var callback: VideoDecoder.Callback? = null

        fun output(time: Long) = callback?.onDecodedFrame(VideoFrame(JavaI420Stub, 0, time), null, null)

        override fun getImplementationName() = if (hw) "HW" else "SW"

        override fun initDecode(
            settings: VideoDecoder.Settings,
            callback: VideoDecoder.Callback,
        ): VideoCodecStatus {
            this.callback = callback
            fakes += this
            events += "$implementationName ${settings.width}x${settings.height}"
            val refused = hw && (failInit || refuseHardware-- > 0)
            return if (refused) VideoCodecStatus.FALLBACK_SOFTWARE else VideoCodecStatus.OK
        }

        override fun decode(
            frame: EncodedImage,
            info: VideoDecoder.DecodeInfo,
        ): VideoCodecStatus {
            assertEquals(4, frame.buffer.remaining())
            frame.buffer.position(4)
            val time = frame.captureTimeNs
            outputDelayMs?.let { delay ->
                thread {
                    Thread.sleep(delay)
                    callback?.onDecodedFrame(VideoFrame(JavaI420Stub, 0, time), null, null)
                }
            }
            return if (hw && failDecode) VideoCodecStatus.ERROR else VideoCodecStatus.OK
        }

        override fun release(): VideoCodecStatus {
            events += "release $implementationName"
            return VideoCodecStatus.OK
        }
    }

    private val decoder =
        SwitchingAvcDecoder({ w, h -> w >= 96 && h >= 96 }, {
            Fake(it)
        }, { clock }, {}, { drains += it }, { if (holdRetired) retired += it else it() }).apply {
            initDecode(VideoDecoder.Settings(4, 320, 180)) { frame, _, _ -> shown += frame.timestampNs }
        }

    private var captured = 0L

    private fun send(
        width: Int,
        height: Int,
        key: Boolean = true,
        info: VideoDecoder.DecodeInfo? = VideoDecoder.DecodeInfo(false, 0),
    ): VideoCodecStatus {
        val frame =
            EncodedImage
                .builder()
                .setEncodedWidth(width)
                .setEncodedHeight(height)
                .setFrameType(if (key) EncodedImage.FrameType.VideoFrameKey else EncodedImage.FrameType.VideoFrameDelta)
                .setCaptureTimeNs(++captured * 33_000_000)
                .setBuffer(ByteBuffer.allocateDirect(4)) {}
                .createEncodedImage()
        return try {
            decoder.decode(frame, info)
        } finally {
            frame.release()
        }
    }

    @Test fun `tiny Teams preview returns to hardware on first supported keyframe`() {
        assertEquals(VideoCodecStatus.OK, send(140, 78))
        assertEquals(VideoCodecStatus.OK, send(0, 0, false))
        assertEquals(VideoCodecStatus.OK, send(424, 236))
        assertEquals(VideoCodecStatus.OK, send(1280, 720))
        decoder.release()
        assertEquals(listOf("SW 140x78", "release SW", "HW 424x236", "release HW", "HW 1280x720", "release HW"), events)
    }

    @Test fun `a new size waits for pictures still in the codec but never for long`() {
        outputDelayMs = 15
        send(426, 240)
        send(426, 240, key = false)
        send(640, 360)
        assertEquals(listOf(true), drains)

        outputDelayMs = null
        send(640, 360, key = false)
        send(960, 540)
        assertEquals(listOf(true, false), drains)
    }

    @Test fun `the new decoder starts before the old one closes and the old one can no longer output`() {
        holdRetired = true
        send(426, 240)
        send(640, 360)
        assertEquals(listOf("HW 426x240", "HW 640x360"), events)

        fakes[0].output(1_000)
        fakes[1].output(2_000)
        assertEquals(listOf(2_000L), shown.toList())

        retired.single()()
        assertEquals(listOf("HW 426x240", "HW 640x360", "release HW"), events)
    }

    @Test fun `unsupported delta waits for keyframe without feeding hardware`() {
        send(1280, 720)
        assertEquals(VideoCodecStatus.ERROR, send(140, 78, false))
        assertEquals(VideoCodecStatus.OK, send(140, 78))
        assertEquals(listOf("HW 1280x720", "release HW", "SW 140x78"), events)
    }

    @Test fun `driver failure retries same buffer and cools down until a keyframe`() {
        failDecode = true
        assertEquals(VideoCodecStatus.OK, send(640, 360))
        failDecode = false
        clock = 14999
        send(640, 360)
        clock = 16000
        send(640, 360, false)
        assertEquals(3, events.size)
        send(640, 360)
        assertEquals(listOf("HW 640x360", "release HW", "SW 640x360", "release SW", "HW 640x360"), events)
    }

    @Test fun `failed initialization releases hardware and starts software`() {
        failInit = true
        assertEquals(VideoCodecStatus.OK, send(640, 360))
        decoder.release()
        decoder.release()
        assertEquals(listOf("HW 640x360", "release HW", "SW 640x360", "release SW"), events)
    }

    @Test fun `a phone that refuses a second codec gets hardware back once the old one is closed`() {
        send(426, 240)
        refuseHardware = 1
        send(640, 360)
        assertEquals(listOf("HW 426x240", "release HW", "HW 640x360", "release HW", "HW 640x360"), events)
    }

    @Test fun `native null decode metadata works across software and hardware`() {
        assertEquals(VideoCodecStatus.OK, send(140, 78, info = null))
        assertEquals(VideoCodecStatus.OK, send(424, 236, info = null))
        assertEquals(VideoCodecStatus.OK, send(0, 0, key = false, info = null))
        assertEquals(listOf("SW 140x78", "release SW", "HW 424x236"), events)
        assertEquals(VideoCodecStatus.ERR_PARAMETER, decoder.decode(null, null))
    }
}
