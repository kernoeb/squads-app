package com.squads.app.calling.signaling

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream

class TrouterCallEventParserTest {
    private val samplePushPayload =
        JSONObject()
            .put(
                "callNotification",
                JSONObject()
                    .put("from", JSONObject().put("id", "8:orgid:caller1").put("displayName", "Alice"))
                    .put("to", JSONObject().put("participantId", "part-1"))
                    .put("links", JSONObject().put("attach", "https://cc.skype.com/attach")),
            ).put(
                "conversationInvitation",
                JSONObject()
                    .put("conversationController", "https://conv.skype.com/c")
                    .put("isMultiParty", false),
            ).put("debugContent", JSONObject().put("callId", "call-42").put("participantId", "part-1"))
            .toString()

    @Test
    fun `decodes plain gp and zlib cp incoming call pushes`() {
        val gpB64 = Base64.getEncoder().encodeToString(samplePushPayload.toByteArray())
        val plainPush = JSONObject().put("evt", 107).put("gp", gpB64).toString()
        val parsedPlain = TrouterCallEventParser.decodeIncomingCallPush(plainPush)
        assertNotNull(parsedPlain)
        assertEquals("call-42", parsedPlain!!.callId)
        assertEquals("Alice", parsedPlain.callerName)
        assertEquals("https://cc.skype.com/attach", parsedPlain.links["attach"])
        assertFalse(parsedPlain.isVideo)

        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos).use { it.write(samplePushPayload.toByteArray()) }
        val cpB64 = Base64.getEncoder().encodeToString(baos.toByteArray())
        val compressedPush = JSONObject().put("evt", 109).put("cp", cpB64).toString()
        val parsedCompressed = TrouterCallEventParser.decodeIncomingCallPush(compressedPush)
        assertNotNull(parsedCompressed)
        assertEquals("call-42", parsedCompressed!!.callId)
        assertTrue(parsedCompressed.isVideo)
    }

    @Test
    fun `decodes gzip base64 callback and classifies acceptance`() {
        val payload =
            JSONObject()
                .put(
                    "callAcceptance",
                    JSONObject()
                        .put("controllerName", "mixer")
                        .put("callKeepAliveInterval", 30)
                        .put("mediaContent", JSONObject().put("blob", "v=0\r\n").put("fromMixer", true))
                        .put("links", JSONObject().put("acknowledgement", "https://cc.skype.com/ack")),
                ).toString()
        val gz = ByteArrayOutputStream()
        GZIPOutputStream(gz).use { it.write(payload.toByteArray()) }
        val b64 = Base64.getEncoder().encodeToString(gz.toByteArray())

        val decoded = TrouterCallEventParser.decodeCallbackBody(b64, "gzip")
        val autoDecoded = TrouterCallEventParser.decodeCallbackBody(b64, null)
        assertEquals(decoded.toString(), autoDecoded.toString())
        val classified = TrouterCallEventParser.classifyCallback("/t/callAgent/call-99/tag12345/call/acceptance/", decoded)
        assertNotNull(classified)
        assertEquals("call-99", classified!!.first)
        val acc = classified.second as CallCallbackEvent.Acceptance
        assertEquals("v=0\r\n", acc.sdp)
        assertEquals(30L, acc.keepAliveSeconds)
        assertFalse(acc.inLobby)
        assertEquals("https://cc.skype.com/ack", acc.links["acknowledgement"])
    }

    @Test
    fun `applies delta roster updates for join mute and leave`() {
        val joined =
            JSONObject().put(
                "participants",
                JSONObject().put(
                    "8:orgid:u1",
                    JSONObject()
                        .put("state", "active")
                        .put("details", JSONObject().put("displayName", "Bob"))
                        .put(
                            "endpoints",
                            JSONObject().put("ep1", JSONObject().put("state", JSONObject().put("isMuted", true))),
                        ),
                ),
            )
        val afterJoin = TrouterCallEventParser.applyRosterUpdate(emptyMap(), joined)
        assertEquals(1, afterJoin.size)
        assertEquals("Bob", afterJoin["8:orgid:u1"]?.displayName)
        assertTrue(afterJoin["8:orgid:u1"]?.isMuted == true)

        val left =
            JSONObject().put(
                "participants",
                JSONObject().put("8:orgid:u1", JSONObject().put("state", "inactive")),
            )
        val afterLeave = TrouterCallEventParser.applyRosterUpdate(afterJoin, left)
        assertTrue(afterLeave.isEmpty())
    }

    @Test
    fun `extracts applicationsharing-video from second endpoint of same user while skipping ownEndpointId`() {
        val streams =
            org.json
                .JSONArray()
                .put(
                    JSONObject()
                        .put("type", "applicationsharing-video")
                        .put("label", "applicationsharing-video")
                        .put("sourceId", 632)
                        .put("direction", "sendrecv"),
                )
        val ownStreams =
            org.json
                .JSONArray()
                .put(
                    JSONObject()
                        .put("type", "applicationsharing-video")
                        .put("label", "applicationsharing-video")
                        .put("sourceId", 207)
                        .put("direction", "sendrecv"),
                )
        val roster =
            JSONObject().put(
                "participants",
                JSONObject().put(
                    "8:orgid:me",
                    JSONObject()
                        .put("state", "active")
                        .put("details", JSONObject().put("displayName", "Me"))
                        .put(
                            "endpoints",
                            JSONObject()
                                .put("ep-phone", JSONObject().put("call", JSONObject().put("mediaStreams", ownStreams)))
                                .put("ep-pc", JSONObject().put("call", JSONObject().put("mediaStreams", streams))),
                        ),
                ),
            )
        val parsed = TrouterCallEventParser.applyRosterUpdate(emptyMap(), roster, ownEndpointId = "ep-phone")
        assertEquals(632L, parsed["8:orgid:me"]?.screenSourceId)
    }

    @Test
    fun `routedUrl proxies skype backend hosts through flightproxy and rejects untrusted hosts`() {
        assertEquals(
            "https://api.flightproxy.teams.microsoft.com/api/v2/ep/eu.cc.skype.com/v1/call/123?a=1",
            FlightProxySignaling.routedUrl("https://eu.cc.skype.com/v1/call/123?a=1"),
        )
        assertEquals(
            FlightProxySignaling.EPCONV_URL,
            FlightProxySignaling.routedUrl(FlightProxySignaling.EPCONV_URL),
        )
        assertThrows(IllegalArgumentException::class.java) {
            FlightProxySignaling.routedUrl("https://evil.example.com/v1/call")
        }
    }

    @Test
    fun `conversation diagnostics retain only known numeric codes`() {
        val body =
            JSONObject(
                """{"conversationEnd":{"code":403,"subCode":"1234","phrase":"private"},"token":{"code":42},"error":{"code":"private"}}""",
            )
        assertEquals(mapOf("conversationEnd.code" to 403, "conversationEnd.subCode" to 1234), TrouterCallEventParser.endCodes(body))
    }
}
