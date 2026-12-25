package com.squads.app.calling.signaling

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NgcSdpTranslatorTest {
    private val sampleBrowserOffer =
        listOf(
            "v=0",
            "o=- 12345 2 IN IP4 127.0.0.1",
            "s=-",
            "t=0 0",
            "a=group:BUNDLE 0",
            "a=extmap-allow-mixed",
            "a=msid-semantic: WMS stream1",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111 63 126",
            "c=IN IP4 0.0.0.0",
            "a=rtcp:9 IN IP4 0.0.0.0",
            "a=ice-ufrag:ufrag1",
            "a=ice-pwd:pwd1234567890123456789012",
            "a=fingerprint:sha-256 AA:BB:CC",
            "a=setup:actpass",
            "a=mid:0",
            "a=extmap:2 http://www.webrtc.org/experiments/rtp-hdrext/abs-send-time",
            "a=extmap:3 http://www.webrtc.org/experiments/rtp-hdrext/playout-delay",
            "a=sendrecv",
            "a=rtcp-mux",
            "a=rtpmap:111 opus/48000/2",
            "a=fmtp:111 minptime=10;useinbandfec=1",
            "a=rtpmap:63 red/48000/2",
            "a=fmtp:63 111/111",
            "a=rtpmap:126 telephone-event/8000",
            "a=ssrc:424242 cname:localcname",
            "a=ssrc:424242 msid:stream1 track1",
            "",
        ).joinToString("\r\n")

    @Test
    fun `withTeamsRedPayload renumbers audio RED from 63 to 97`() {
        val renumbered = NgcSdpTranslator.withTeamsRedPayload(sampleBrowserOffer)
        assertTrue(renumbered.contains("m=audio 9 UDP/TLS/RTP/SAVPF 111 97 126"))
        assertTrue(renumbered.contains("a=rtpmap:97 red/48000/2"))
        assertTrue(renumbered.contains("a=fmtp:97 111/111"))
        assertFalse(renumbered.contains("a=rtpmap:63"))
    }

    @Test
    fun `toTeamsOffer produces Teams NGC SDP with RTP SAVP and metadata`() {
        val normalized = NgcSdpTranslator.withTeamsRedPayload(sampleBrowserOffer)
        val signaled = NgcSdpTranslator.toTeamsOffer(normalized) { 1000L }

        assertEquals(1, signaled.lines.size)
        assertEquals(LineRole.MAIN_AUDIO, signaled.lines.first().role)
        assertTrue(signaled.sdp.contains("b=CT:4000"))
        assertTrue(signaled.sdp.contains("m=audio 1234 RTP/SAVP 111 97 126"))
        assertTrue(signaled.sdp.contains("a=rtpmap:97 RED/8000"))
        assertTrue(signaled.sdp.contains("a=x-ssrc-range:424242-424242"))
        assertTrue(signaled.sdp.contains("a=label:main-audio"))
        assertTrue(signaled.sdp.contains("http:\\\\www.webrtc.org\\experiments\\rtp-hdrext\\abs-send-time"))
        assertFalse(signaled.sdp.contains("playout-delay"))
    }

    @Test
    fun `toBrowserAnswer translates Teams answer back for WebRTC`() {
        val normalized = NgcSdpTranslator.withTeamsRedPayload(sampleBrowserOffer)
        val signaled = NgcSdpTranslator.toTeamsOffer(normalized) { 1000L }
        val teamsAnswer =
            listOf(
                "v=0",
                "o=- 999 1 IN IP4 52.114.0.9",
                "s=-",
                "c=IN IP4 52.114.0.9",
                "t=0 0",
                "m=audio 50000 RTP/SAVP 111 97",
                "c=IN IP4 52.114.0.9",
                "a=x-ssrc-range:700000-700099",
                "a=rtpmap:111 opus/48000/2",
                "a=rtpmap:97 RED/8000",
                "a=fmtp:111 usedtx=1",
                "a=ice-ufrag:remufrag",
                "a=ice-pwd:rempwd12345678901234567890",
                "a=fingerprint:sha-256 11:22:33",
                "a=setup:active",
                "a=mid:0",
                "a=sendrecv",
                "a=candidate:1 1 TCP-PASS 12345 52.114.0.9 50000 typ relay MTURNID 99",
                "a=rtcp-mux",
                "",
            ).joinToString("\r\n")

        val browserAnswer = NgcSdpTranslator.toBrowserAnswer(teamsAnswer, signaled, normalized)
        assertTrue(browserAnswer.contains("m=audio 50000 UDP/TLS/RTP/SAVPF 111 97"))
        assertTrue(browserAnswer.contains("a=rtpmap:97 red/48000/2"))
        assertTrue(browserAnswer.contains("useinbandfec=1"))
        assertTrue(browserAnswer.contains("maxaveragebitrate=40000"))
        assertTrue(browserAnswer.contains("a=candidate:1 1 tcp 12345 52.114.0.9 50000 typ relay tcptype passive"))
        assertFalse(browserAnswer.contains("MTURNID"))
        assertTrue(browserAnswer.contains("a=ssrc:700000 cname:teams700000"))
    }

    @Test
    fun `teamsCandidate formats UDP TCP and drops mDNS local`() {
        assertEquals(
            "842163049 1 UDP 1677729535 203.0.113.7 61001 typ srflx raddr 10.0.0.2 rport 61001",
            NgcSdpTranslator.teamsCandidate(
                "candidate:842163049 1 udp 1677729535 203.0.113.7 61001 typ srflx raddr 10.0.0.2 rport 61001 generation 0 ufrag abc",
            ),
        )
        assertEquals(
            "1 1 TCP-ACT 1518280447 10.0.0.2 9 typ host",
            NgcSdpTranslator.teamsCandidate("a=candidate:1 1 tcp 1518280447 10.0.0.2 9 typ host tcptype active generation 0"),
        )
        assertNull(
            NgcSdpTranslator.teamsCandidate("candidate:2 1 udp 2122260223 abcd-1234.local 50000 typ host generation 0"),
        )
    }

    @Test
    fun `withCandidates promotes relay candidate to default transport`() {
        val teams = NgcSdpTranslator.toTeamsOffer(NgcSdpTranslator.withTeamsRedPayload(sampleBrowserOffer)) { 1000L }.sdp
        val gathered =
            listOf(
                "candidate:1 1 udp 2122260223 10.0.0.2 50000 typ host generation 0 ufrag ufrag1",
                "candidate:3 1 udp 41885439 52.114.0.9 3480 typ relay raddr 203.0.113.7 rport 61001 generation 0 ufrag ufrag1",
            )
        val updated = NgcSdpTranslator.withCandidates(teams, gathered, isOffer = true)
        assertTrue(updated.contains("m=audio 3480 RTP/SAVP"))
        assertTrue(updated.contains("c=IN IP4 52.114.0.9"))
        assertTrue(updated.contains("a=candidate:3 1 UDP 41885439 52.114.0.9 3480 typ relay"))
        assertFalse(updated.contains("10.10.10.10"))
    }

    @Test
    fun `toTeamsOffer labels screenShareMid and extractStreamIds reads x-source-streamid`() {
        val multiLineOffer =
            sampleBrowserOffer +
                listOf(
                    "m=video 9 UDP/TLS/RTP/SAVPF 102 103 96",
                    "c=IN IP4 0.0.0.0",
                    "a=mid:1",
                    "a=sendrecv",
                    "a=rtpmap:102 H264/90000",
                    "a=rtpmap:103 rtx/90000",
                    "a=fmtp:103 apt=102",
                    "a=rtpmap:96 VP8/90000",
                    "a=rtcp-mux",
                    "m=video 9 UDP/TLS/RTP/SAVPF 102 103",
                    "c=IN IP4 0.0.0.0",
                    "a=mid:2",
                    "a=recvonly",
                    "a=rtpmap:102 H264/90000",
                    "a=rtpmap:103 rtx/90000",
                    "a=fmtp:103 apt=102",
                    "a=rtcp-mux",
                    "",
                ).joinToString("\r\n")

        val signaled = NgcSdpTranslator.toTeamsOffer(multiLineOffer, screenShareMids = setOf("2")) { 2000L }
        assertEquals(listOf(LineRole.MAIN_AUDIO, LineRole.MAIN_VIDEO, LineRole.SCREEN_SHARE), signaled.lines.map { it.role })
        assertTrue(signaled.sdp.contains("a=label:main-video"))
        assertTrue(signaled.sdp.contains("a=label:applicationsharing-video"))
        assertFalse(signaled.sdp.contains("VP8/90000"))

        val teamsAnswer =
            listOf(
                "v=0",
                "o=- 1 1 IN IP4 52.114.0.9",
                "s=-",
                "t=0 0",
                "m=audio 50000 RTP/SAVP 111",
                "c=IN IP4 52.114.0.9",
                "a=mid:0",
                "a=x-source-streamid:101",
                "a=rtpmap:111 opus/48000/2",
                "a=sendrecv",
                "m=video 50000 RTP/SAVP 102",
                "c=IN IP4 52.114.0.9",
                "a=mid:1",
                "a=x-source-streamid:202",
                "a=rtpmap:102 H264/90000",
                "a=sendrecv",
                "m=video 50000 RTP/SAVP 102",
                "c=IN IP4 52.114.0.9",
                "a=mid:2",
                "a=x-source-streamid:303",
                "a=rtpmap:102 H264/90000",
                "a=sendonly",
                "",
            ).joinToString("\r\n")

        val streamIds = NgcSdpTranslator.extractStreamIds(teamsAnswer, signaled)
        assertEquals(mapOf("0" to 101L, "1" to 202L, "2" to 303L), streamIds)
    }
}
