package com.squads.app.calling.signaling

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Callback URLs invented under Trouter `surl`; Trouter routes them directly to our open WebSocket.
 */
class CallbackLinks(
    surl: String,
    val callId: String,
) {
    private val base: String = if (surl.endsWith("/")) surl else "$surl/"

    fun link(
        scope: String,
        event: String,
    ): String {
        val tag =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(8)
        return "${base}callAgent/$callId/$tag/$scope/$event/"
    }

    fun conversation(event: String): String = link("conversation", event)

    fun call(event: String): String = link("call", event)
}

data class CallParticipant(
    val mri: String,
    val displayName: String,
    val isMuted: Boolean = false,
    val inLobby: Boolean = false,
    val videoSourceId: Long? = null,
    val screenSourceId: Long? = null,
)

data class IncomingCallNotification(
    val callId: String,
    val participantId: String,
    val callerMri: String,
    val callerName: String,
    val links: Map<String, String>,
    val offerSdp: String?,
    val controllerName: String?,
    val conversationController: String?,
    val isMultiParty: Boolean,
    val subject: String?,
    val threadId: String?,
    val isVideo: Boolean,
)

sealed class CallCallbackEvent {
    data class Acceptance(
        val sdp: String,
        val fromMixer: Boolean,
        val links: Map<String, String>,
        val controllerName: String?,
        val keepAliveSeconds: Long?,
    ) : CallCallbackEvent() {
        val inLobby: Boolean get() = controllerName == "lobby"
    }

    data class Progress(
        val status: String,
    ) : CallCallbackEvent()

    data class MediaAnswer(
        val sdp: String,
        val fromMixer: Boolean,
        val links: Map<String, String>,
    ) : CallCallbackEvent()

    data class MediaRenegotiation(
        val sdp: String,
        val newOffer: Boolean,
        val escalation: Boolean,
        val links: Map<String, String>,
    ) : CallCallbackEvent()

    data class MediaAcknowledgement(
        val links: Map<String, String>,
    ) : CallCallbackEvent()

    data class RosterUpdate(
        val body: JSONObject,
    ) : CallCallbackEvent()

    data class ConversationUpdate(
        val body: JSONObject,
    ) : CallCallbackEvent()

    data object AdmitFailed : CallCallbackEvent()

    data class CallEnded(
        val code: Int,
        val subCode: Int,
        val phrase: String,
    ) : CallCallbackEvent()

    data object ConversationEnd : CallCallbackEvent()

    data class Other(
        val scope: String,
        val event: String,
    ) : CallCallbackEvent()
}

object TrouterCallEventParser {
    const val EVT_TEAMS_CALL = 107
    const val EVT_GROUP_VIDEO_CALL = 109
    private const val CALLBACK_ROOT = "callAgent/"

    fun decodeCallbackBody(
        body: String,
        contentEncoding: String?,
    ): JSONObject {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return JSONObject()
        val isGzip = contentEncoding.equals("gzip", ignoreCase = true) || trimmed.startsWith("H4sI")
        val text =
            if (isGzip) {
                val compressed = Base64.getDecoder().decode(trimmed)
                GZIPInputStream(ByteArrayInputStream(compressed)).bufferedReader().use { it.readText() }
            } else {
                trimmed
            }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    /**
     * Parses `path` like `/...callAgent/<callId>/<tag>/<call|conversation>/<event>/` into `(callId, event)`.
     */
    fun classifyCallback(
        urlOrPath: String,
        body: JSONObject,
    ): Pair<String, CallCallbackEvent>? {
        val idx = urlOrPath.indexOf(CALLBACK_ROOT)
        if (idx < 0) return null
        val rest = urlOrPath.substring(idx + CALLBACK_ROOT.length).trimEnd('/')
        val parts = rest.split('/')
        if (parts.size < 4) return null
        val callId = parts[0]
        val scope = parts[2]
        val eventName = parts[3]

        val event =
            when (scope to eventName) {
                "call" to "acceptance" -> parseAcceptance(body) ?: return null
                "call" to "progress" -> {
                    val status = body.optJSONObject("callProgress")?.optString("status", "")?.lowercase() ?: ""
                    CallCallbackEvent.Progress(status)
                }
                "call" to "mediaAnswer" -> parseMediaAnswer(body) ?: return null
                "call" to "mediaRenegotiation" -> parseRenegotiation(body) ?: return null
                "call" to "mediaAcknowledgement" -> CallCallbackEvent.MediaAcknowledgement(collectLinks(body))
                "call" to "end" -> {
                    val end = body.optJSONObject("callEnd")
                    CallCallbackEvent.CallEnded(
                        code = end?.optInt("code", 0) ?: 0,
                        subCode = end?.optInt("subCode", 0) ?: 0,
                        phrase = end?.optString("phrase", "") ?: "",
                    )
                }
                "conversation" to "rosterUpdate" -> CallCallbackEvent.RosterUpdate(body)
                "conversation" to "conversationUpdate" -> CallCallbackEvent.ConversationUpdate(body)
                "conversation" to "conversationEnd" -> CallCallbackEvent.ConversationEnd
                "conversation" to "admitParticipantFailure" -> CallCallbackEvent.AdmitFailed
                else -> CallCallbackEvent.Other(scope, eventName)
            }
        return callId to event
    }

    // Only known paths and integer status codes may reach logcat.
    internal fun endCodes(body: JSONObject): Map<String, Int> =
        buildMap {
            fun visit(
                node: JSONObject,
                prefix: String,
                depth: Int,
            ) {
                for (field in listOf("code", "subCode", "subcode", "statusCode", "responseCode")) {
                    node.optString(field).toIntOrNull()?.let { put(prefix + field, it) }
                }
                if (depth == 3) return
                for (field in listOf(
                    "conversationEnd",
                    "conversationTransactionEnd",
                    "callTransactionEnd",
                    "callEnd",
                    "resultInfo",
                    "error",
                    "reason",
                    "diagnostics",
                )) {
                    node.optJSONObject(field)?.let { visit(it, "$prefix$field.", depth + 1) }
                }
            }
            visit(body, "", 0)
        }

    /**
     * Decodes a Trouter push body (`{evt, gp}` or `{evt, cp}`) for incoming calls (`evt` 107 / 109).
     */
    fun decodeIncomingCallPush(rawBody: String): IncomingCallNotification? {
        val push =
            try {
                JSONObject(rawBody)
            } catch (_: Exception) {
                return null
            }
        val evt = push.optInt("evt", -1)
        if (evt != EVT_TEAMS_CALL && evt != EVT_GROUP_VIDEO_CALL) return null

        val payloadJson =
            when {
                push.has("gp") && !push.isNull("gp") -> {
                    val bytes = Base64.getDecoder().decode(push.getString("gp").trim())
                    JSONObject(String(bytes, Charsets.UTF_8))
                }
                push.has("cp") && !push.isNull("cp") -> {
                    val bytes = Base64.getDecoder().decode(push.getString("cp").trim())
                    inflateJson(bytes) ?: return null
                }
                else -> return null
            }

        val notification = payloadJson.optJSONObject("callNotification") ?: return null
        val from = notification.optJSONObject("from") ?: return null
        val callerMri = from.optString("id", "").ifBlank { return null }
        val callerName = from.optString("displayName", "").ifBlank { callerMri }
        val links = stringLinks(notification.optJSONObject("links"))
        val attach = links["attach"] ?: return null

        val debug = payloadJson.optJSONObject("debugContent")
        val participantId =
            debug?.optString("participantId", "")?.ifBlank { null }
                ?: notification.optJSONObject("to")?.optString("participantId", "")
                ?: ""
        val callId = debug?.optString("callId", "")?.ifBlank { null } ?: attach
        val invitation = payloadJson.optJSONObject("conversationInvitation")
        val modalities = notification.optJSONArray("callModalities")
        var hasVideo = evt == EVT_GROUP_VIDEO_CALL
        if (modalities != null) {
            for (i in 0 until modalities.length()) {
                if (modalities.optString(i) == "Video") hasVideo = true
            }
        }
        val offerSdp = notification.optJSONObject("mediaContent")?.optString("blob", "")?.ifBlank { null }

        return IncomingCallNotification(
            callId = callId,
            participantId = participantId,
            callerMri = callerMri,
            callerName = callerName,
            links = links,
            offerSdp = offerSdp,
            controllerName = notification.optString("controllerName", "").ifBlank { null },
            conversationController = invitation?.optString("conversationController", "")?.ifBlank { null },
            isMultiParty = invitation?.optBoolean("isMultiParty", false) ?: false,
            subject = invitation?.optString("subject", "")?.ifBlank { null },
            threadId = payloadJson.optJSONObject("groupChat")?.optString("threadId", "")?.ifBlank { null },
            isVideo = hasVideo,
        )
    }

    fun applyRosterUpdate(
        current: Map<String, CallParticipant>,
        body: JSONObject,
        ownEndpointId: String? = null,
        ownMri: String? = null,
    ): Map<String, CallParticipant> {
        val participantsObj = body.optJSONObject("participants") ?: return current
        val next = current.toMutableMap()
        val keys = participantsObj.keys()
        while (keys.hasNext()) {
            val mri = keys.next()
            val entry = participantsObj.optJSONObject(mri)
            val state = entry?.optString("state", "")
            if (entry == null || state == "inactive") {
                next.remove(mri)
                continue
            }
            if (state.isNullOrEmpty()) continue
            val existing = next[mri]
            val details = entry.optJSONObject("details")
            val name =
                details?.optString("displayName", "")?.ifBlank { null }
                    ?: entry.optString("displayName", "").ifBlank { null }
                    ?: existing?.displayName
                    ?: mri.removePrefix("8:orgid:")
            val endpoints = entry.optJSONObject("endpoints")
            var muted = existing?.isMuted ?: false
            val inLobby = endpoints?.let(::waitsInLobby) ?: existing?.inLobby ?: false
            // A reduced update can leave the streams out. That does not mean the camera is off.
            val hasStreams = endpoints != null && listsStreams(endpoints)
            val keepStreams = !hasStreams && !inLobby
            var videoSourceId = if (keepStreams) existing?.videoSourceId else null
            var screenSourceId = if (keepStreams) existing?.screenSourceId else null
            if (endpoints != null) {
                val epKeys = endpoints.keys()
                while (epKeys.hasNext()) {
                    val epId = epKeys.next()
                    val ep = endpoints.optJSONObject(epId) ?: continue
                    val epState = ep.optJSONObject("endpointState")?.optJSONObject("state") ?: ep.optJSONObject("state")
                    if (epState != null && epState.has("isMuted")) {
                        muted = epState.optBoolean("isMuted", muted)
                    }
                    // Skip our own phone endpoint when looking for remote video/screen sources,
                    // but DO allow other endpoints of the same user (e.g. desktop PC sharing screen).
                    if (ownEndpointId != null && epId.equals(ownEndpointId, ignoreCase = true)) continue
                    val streams = ep.optJSONObject("call")?.optJSONArray("mediaStreams")
                    if (streams != null) {
                        for (i in 0 until streams.length()) {
                            val st = streams.optJSONObject(i) ?: continue
                            val type = st.optString("type", "").lowercase()
                            val label = st.optString("label", "").lowercase()
                            val isScreen = type == "applicationsharing-video" || label == "applicationsharing-video"
                            val isVideo = type == "video"
                            if (!isVideo && !isScreen) continue
                            val dir = st.optString("direction", "").lowercase()
                            if (dir != "sendonly" && dir != "sendrecv") continue
                            val sourceId = st.optLong("sourceId", -1L).takeIf { it > 0L } ?: continue
                            if (isScreen) {
                                screenSourceId = sourceId
                            } else if (mri != ownMri) {
                                // Teams keeps listing our own camera for a while after a call that was cut off.
                                videoSourceId = sourceId
                            }
                        }
                    }
                }
            }
            next[mri] =
                CallParticipant(
                    mri = mri,
                    displayName = name,
                    isMuted = muted,
                    inLobby = inLobby,
                    videoSourceId = videoSourceId,
                    screenSourceId = screenSourceId,
                )
        }
        return next
    }

    private fun listsStreams(endpoints: JSONObject): Boolean =
        endpoints
            .keys()
            .asSequence()
            .any { endpoints.optJSONObject(it)?.optJSONObject("call")?.optJSONArray("mediaStreams") != null }

    /** What an update holds, without names or ids, so it can go to logcat. */
    internal fun rosterShape(body: JSONObject): String {
        val people = body.optJSONObject("participants") ?: return "none"
        return people
            .keys()
            .asSequence()
            .mapNotNull(people::optJSONObject)
            .joinToString { person ->
                val endpoints = person.optJSONObject("endpoints")
                val detail =
                    when {
                        endpoints == null -> "no-endpoints"
                        listsStreams(endpoints) -> "streams"
                        else -> "no-streams"
                    }
                "${person.optString("state", "?")}/$detail"
            }
    }

    // Someone waiting has a "lobby" entry on an endpoint, and no "call" entry until they are let in.
    // Null when a reduced update has neither.
    private fun waitsInLobby(endpoints: JSONObject): Boolean? {
        val all =
            endpoints
                .keys()
                .asSequence()
                .mapNotNull(endpoints::optJSONObject)
                .toList()
        return when {
            all.any { !it.isNull("call") } -> false
            all.any { !it.isNull("lobby") } -> true
            else -> null
        }
    }

    private fun parseAcceptance(body: JSONObject): CallCallbackEvent.Acceptance? {
        val accepted = body.optJSONObject("callAcceptance") ?: return null
        val media = accepted.optJSONObject("mediaContent") ?: return null
        val sdp = media.optString("blob", "").ifBlank { return null }
        val keepAlive =
            if (accepted.has("callKeepAliveInterval") && !accepted.isNull("callKeepAliveInterval")) {
                accepted.optLong("callKeepAliveInterval", 0L).takeIf { it > 0L }
            } else {
                null
            }
        return CallCallbackEvent.Acceptance(
            sdp = sdp,
            fromMixer = media.optBoolean("fromMixer", false),
            links = stringLinks(accepted.optJSONObject("links")),
            controllerName = accepted.optString("controllerName", "").ifBlank { null },
            keepAliveSeconds = keepAlive,
        )
    }

    private fun parseMediaAnswer(body: JSONObject): CallCallbackEvent.MediaAnswer? {
        val answer = body.optJSONObject("mediaAnswer") ?: return null
        val media = answer.optJSONObject("mediaContent") ?: return null
        val sdp = media.optString("blob", "").ifBlank { return null }
        return CallCallbackEvent.MediaAnswer(
            sdp = sdp,
            fromMixer = media.optBoolean("fromMixer", false),
            links = stringLinks(answer.optJSONObject("links")),
        )
    }

    private fun parseRenegotiation(body: JSONObject): CallCallbackEvent.MediaRenegotiation? {
        val holder =
            if (body.has("mediaContent")) {
                body
            } else {
                var found: JSONObject? = null
                val keys = body.keys()
                while (keys.hasNext()) {
                    val child = body.optJSONObject(keys.next())
                    if (child != null && child.has("mediaContent")) {
                        found = child
                        break
                    }
                }
                found
            } ?: return null
        val media = holder.optJSONObject("mediaContent") ?: return null
        val sdp = media.optString("blob", "").ifBlank { return null }
        val links = collectLinks(body) + stringLinks(holder.optJSONObject("links"))
        return CallCallbackEvent.MediaRenegotiation(
            sdp = sdp,
            newOffer = media.optBoolean("newOffer", false),
            escalation =
                media.optBoolean("escalationOccurring", false) ||
                    media.optBoolean("isTwoPartyToMultiPartyEscalation", false),
            links = links,
        )
    }

    internal fun stringLinks(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            val url =
                when (v) {
                    is String -> v
                    is JSONObject -> v.optString("href", "")
                    else -> ""
                }
            if (url.isNotEmpty()) map[k] = url
        }
        return map
    }

    private fun collectLinks(
        obj: JSONObject,
        depth: Int = 0,
    ): Map<String, String> {
        if (depth > 6) return emptyMap()
        val out = LinkedHashMap<String, String>()
        obj.optJSONObject("links")?.let { out.putAll(stringLinks(it)) }
        val keys = obj.keys()
        while (keys.hasNext()) {
            val child = obj.optJSONObject(keys.next())
            if (child != null) out.putAll(collectLinks(child, depth + 1))
        }
        return out
    }

    private fun inflateJson(bytes: ByteArray): JSONObject? {
        // Try zlib, then raw deflate, then gzip (same order as rusty-teams push.rs).
        tryInflate { InflaterInputStream(ByteArrayInputStream(bytes)) }?.let { return it }
        tryInflate { InflaterInputStream(ByteArrayInputStream(bytes), Inflater(true)) }?.let { return it }
        tryInflate { GZIPInputStream(ByteArrayInputStream(bytes)) }?.let { return it }
        return null
    }

    private fun tryInflate(streamFactory: () -> java.io.InputStream): JSONObject? =
        try {
            streamFactory().bufferedReader().use { JSONObject(it.readText()) }
        } catch (_: Exception) {
            null
        }
}
