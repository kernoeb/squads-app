package com.squads.app.calling

import com.squads.app.calling.media.SwitchingAvcDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.webrtc.EncodedImage
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoDecoder
import java.nio.ByteBuffer

class SwitchingAvcDecoderTest {
    private val events = mutableListOf<String>()
    private var clock = 0L
    private var failInit = false
    private var failDecode = false

    private inner class Fake(
        val hw: Boolean,
    ) : VideoDecoder {
        override fun getImplementationName() = if (hw) "HW" else "SW"

        override fun initDecode(
            settings: VideoDecoder.Settings,
            callback: VideoDecoder.Callback,
        ): VideoCodecStatus {
            events += "$implementationName ${settings.width}x${settings.height}"
            return if (hw && failInit) VideoCodecStatus.FALLBACK_SOFTWARE else VideoCodecStatus.OK
        }

        override fun decode(
            frame: EncodedImage,
            info: VideoDecoder.DecodeInfo,
        ): VideoCodecStatus {
            assertEquals(4, frame.buffer.remaining())
            frame.buffer.position(4)
            return if (hw && failDecode) VideoCodecStatus.ERROR else VideoCodecStatus.OK
        }

        override fun release(): VideoCodecStatus {
            events += "release $implementationName"
            return VideoCodecStatus.OK
        }
    }

    private val decoder =
        SwitchingAvcDecoder({ w, h -> w >= 96 && h >= 96 }, { Fake(it) }, { clock }, {}).apply {
            initDecode(VideoDecoder.Settings(4, 320, 180)) { _, _, _ -> }
        }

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
        assertEquals(listOf("SW 140x78", "release SW", "HW 424x236", "release HW"), events)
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

    @Test fun `native null decode metadata works across software and hardware`() {
        assertEquals(VideoCodecStatus.OK, send(140, 78, info = null))
        assertEquals(VideoCodecStatus.OK, send(424, 236, info = null))
        assertEquals(VideoCodecStatus.OK, send(0, 0, key = false, info = null))
        assertEquals(listOf("SW 140x78", "release SW", "HW 424x236"), events)
        assertEquals(VideoCodecStatus.ERR_PARAMETER, decoder.decode(null, null))
    }
}
