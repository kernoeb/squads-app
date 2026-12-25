package com.squads.app.calling.signaling

import com.squads.app.calling.CallHost
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class LocalParticipant(
    val mri: String,
    val displayName: String,
    val endpointId: String,
    val participantId: String = UUID.randomUUID().toString(),
    val languageId: String = "en-US",
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("id", mri)
            .put("displayName", displayName)
            .put("endpointId", endpointId)
            .put("participantId", participantId)
            .put("languageId", languageId)
}

data class Callee(
    val mri: String,
    val displayName: String,
)

sealed class InviteTarget {
    data object Echo : InviteTarget()

    data class People(
        val callees: List<Callee>,
        val threadId: String,
    ) : InviteTarget()

    data class Meeting(
        val target: MeetingTarget,
    ) : InviteTarget()

    val isOneToOne: Boolean
        get() = this is People && callees.size == 1 && threadId.endsWith(ONE_TO_ONE_SUFFIX)

    companion object {
        private const val ONE_TO_ONE_SUFFIX = "@unq.gbl.spaces"
    }
}

data class SignalingConversation(
    val controller: String,
    val links: Map<String, String>,
    val chatThread: String? = null,
    val roster: JSONObject? = null,
)

data class AttachedCall(
    val offerSdp: String?,
    val links: Map<String, String>,
    val conversation: SignalingConversation?,
)

/**
 * Teams NGC / FlightProxy HTTP signaling client, ported from `rusty-teams/crates/calling/src/signaling.rs`.
 */
@Singleton
class FlightProxySignaling
    @Inject
    constructor(
        private val api: CallHost,
    ) {
        private var endpointStateSeq = 2

        private fun headers(chainId: String): Map<String, String> {
            val region = api.region ?: "de"
            return mapOf(
                "X-Microsoft-Skype-Chain-ID" to chainId,
                "X-Microsoft-Skype-Message-ID" to UUID.randomUUID().toString(),
                "X-Microsoft-Skype-Client" to CLIENT_HEADER,
                "MS-Teams-Region" to region,
                "MS-Teams-Partition" to "${region}01",
                "MS-Teams-Ring" to "general",
                "X-MS-Migration" to "True",
            )
        }

        private suspend fun postJson(
            url: String,
            body: JSONObject,
            chainId: String,
        ): JSONObject {
            val targetUrl = routedUrl(url)
            val token = api.getIc3Token()
            val raw =
                api.httpPostRaw(
                    url = targetUrl,
                    body = body.toString(),
                    contentType = "application/json",
                    headers = headers(chainId),
                    token = token,
                )
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }

        private suspend fun deleteJson(
            url: String,
            body: JSONObject,
            chainId: String,
        ) {
            val targetUrl = routedUrl(url)
            val token = api.getIc3Token()
            api.httpDeleteRaw(
                url = targetUrl,
                body = body.toString(),
                contentType = "application/json",
                headers = headers(chainId),
                token = token,
            )
        }

        suspend fun createConversation(
            from: LocalParticipant,
            offerSdp: String,
            mediaLegId: String,
            callbacks: CallbackLinks,
            target: InviteTarget,
            modalities: List<String> = listOf("Audio"),
            direct: Boolean = false,
            chainId: String,
        ): SignalingConversation {
            val body =
                buildEpconvBody(
                    from = from,
                    offerSdp = offerSdp,
                    mediaLegId = mediaLegId,
                    callbacks = callbacks,
                    target = target,
                    modalities = modalities,
                    direct = direct,
                )
            val response = postJson(EPCONV_URL, body, chainId)
            return parseConversation(response)
        }

        suspend fun subscribeMeeting(
            from: LocalParticipant,
            callbacks: CallbackLinks,
            meeting: MeetingTarget,
            chainId: String,
        ): SignalingConversation {
            val body =
                JSONObject()
                    .put("conversationRequest", buildSubscribeRequest(callbacks))
                    .put("participants", JSONObject().put("from", from.toJson()))
                    .put(
                        "groupChat",
                        JSONObject()
                            .put("threadId", meeting.threadId)
                            .put("messageId", meeting.messageId),
                    ).put(
                        "meetingInfo",
                        JSONObject()
                            .put("tenantId", meeting.tenantId)
                            .put("organizerId", meeting.organizerId),
                    ).put("endpointState", buildEndpointState())
            val response = postJson(EPCONV_URL, body, chainId)
            return parseConversation(response)
        }

        suspend fun resolveMeetingByCode(
            from: LocalParticipant,
            callbacks: CallbackLinks,
            meetingCode: String,
            passcode: String?,
            meetingUrl: String,
            chainId: String,
        ): Pair<MeetingTarget, SignalingConversation> {
            val meetingData =
                JSONObject()
                    .put("meetingCode", meetingCode)
                    .put("passcode", passcode ?: JSONObject.NULL)
                    .put("meetingUrl", meetingUrl)
            val body =
                JSONObject()
                    .put("conversationRequest", buildSubscribeRequest(callbacks))
                    .put("participants", JSONObject().put("from", from.toJson()))
                    .put("groupChat", JSONObject.NULL)
                    .put("meetingInfo", JSONObject.NULL)
                    .put("meetingData", meetingData)
                    .put("meetingPreferences", JSONObject().put("shouldResurrect", "resurrect"))
                    .put("endpointState", buildEndpointState())
            val response = postJson(EPCONV_URL, body, chainId)
            val conv = parseConversation(response)
            val groupChat = response.optJSONObject("activeModalities")?.optJSONObject("groupChat")
            val meetingInfo = response.optJSONObject("meetingInfo")
            val threadId =
                groupChat?.optString("threadId", "")?.ifBlank { null }
                    ?: throw IllegalStateException("Meeting not found (missing threadId)")
            val tenantId =
                meetingInfo?.optString("tenantId", "")?.ifBlank { null }
                    ?: response.optString("tenantId", "").ifBlank { null }
                    ?: throw IllegalStateException("Meeting not found (missing tenantId)")
            val organizerId =
                meetingInfo?.optString("organizerId", "")?.ifBlank { null }
                    ?: throw IllegalStateException("Meeting not found (missing organizerId)")
            val messageId = groupChat.optString("messageId", "0").ifBlank { "0" }
            val target =
                MeetingTarget(
                    threadId = threadId,
                    messageId = messageId,
                    tenantId = tenantId,
                    organizerId = organizerId,
                    meetingData = meetingData,
                )
            return target to conv
        }

        suspend fun joinMeeting(
            subscribed: SignalingConversation,
            from: LocalParticipant,
            offerSdp: String,
            mediaLegId: String,
            callbacks: CallbackLinks,
            meeting: MeetingTarget,
            modalities: List<String> = listOf("Audio"),
            chainId: String,
        ): SignalingConversation {
            val body =
                buildEpconvBody(
                    from = from,
                    offerSdp = offerSdp,
                    mediaLegId = mediaLegId,
                    callbacks = callbacks,
                    target = InviteTarget.Meeting(meeting),
                    modalities = modalities,
                    direct = false,
                )
            val response = postJson(subscribed.controller, body, chainId)
            return try {
                val joined = parseConversation(response)
                joined.copy(
                    links = subscribed.links + joined.links,
                    chatThread = joined.chatThread ?: subscribed.chatThread,
                    roster = joined.roster ?: subscribed.roster,
                )
            } catch (_: Exception) {
                subscribed
            }
        }

        suspend fun addEchoBot(
            conversation: SignalingConversation,
            from: LocalParticipant,
            threadId: String?,
            callbacks: CallbackLinks,
            chainId: String,
        ) {
            val url = conversation.links["addParticipantAndModality"] ?: return
            val body =
                JSONObject()
                    .put("disableUnmute", false)
                    .put(
                        "participants",
                        JSONObject()
                            .put("from", from.toJson())
                            .put(
                                "to",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", ECHO_BOT_MRI)
                                        .put("participantId", UUID.randomUUID().toString()),
                                ),
                            ),
                    ).put("participantInvitationData", JSONObject())
                    .put("replacementDetails", JSONObject.NULL)
                    .put("groupContext", JSONObject.NULL)
                    .put(
                        "groupChat",
                        if (threadId != null) {
                            JSONObject().put("threadId", threadId).put("messageId", JSONObject.NULL)
                        } else {
                            JSONObject.NULL
                        },
                    ).put(
                        "links",
                        JSONObject()
                            .put("addParticipantSuccess", callbacks.conversation("addParticipantSuccess"))
                            .put("addParticipantFailure", callbacks.conversation("addParticipantFailure")),
                    )
            postJson(url, body, chainId)
        }

        suspend fun admit(
            conversation: SignalingConversation,
            from: LocalParticipant,
            person: CallParticipant,
            callbacks: CallbackLinks,
            chainId: String,
        ) {
            val url = requireNotNull(conversation.links[ADMIT_LINK]) { "No admit link" }
            postJson(url, buildAdmitBody(from, person, callbacks), chainId)
        }

        suspend fun sendAcceptanceAck(
            ackUrl: String,
            callbacks: CallbackLinks,
            chainId: String,
        ): Map<String, String> {
            val body =
                JSONObject().put(
                    "callAcceptanceAcknowledgement",
                    JSONObject().put("links", buildAcceptanceLinks(callbacks)),
                )
            val resp = postJson(ackUrl, body, chainId)
            return TrouterCallEventParser.stringLinks(resp.optJSONObject("callAcceptanceAcknowledgement")?.optJSONObject("links"))
        }

        suspend fun attachIncoming(
            attachUrl: String,
            from: LocalParticipant,
            callbacks: CallbackLinks,
            controller: String?,
            needsMedia: Boolean,
            chainId: String,
        ): AttachedCall {
            val body =
                JSONObject()
                    .put(
                        "attach",
                        JSONObject()
                            .put("requireMediaContent", needsMedia)
                            .put("links", JSONObject().put("end", callbacks.call("end"))),
                    ).put("capabilities", JSONObject.NULL)
                    .put("endpointCapabilities", ENDPOINT_CAPABILITIES)
            if (controller != null) {
                body.put(
                    "additionalActions",
                    JSONArray().put(
                        JSONObject()
                            .put("name", "join")
                            .put("url", controller)
                            .put("waitForResponse", true)
                            .put(
                                "input",
                                JSONObject()
                                    .put("conversationRequest", buildSubscribeRequest(callbacks))
                                    .put("participants", JSONObject().put("from", from.toJson()))
                                    .put("endpointMetadata", JSONObject().put("holographicCapabilities", 3))
                                    .put("endpointCapabilities", ENDPOINT_CAPABILITIES),
                            ),
                    ),
                )
            }
            val response = postJson(attachUrl, body, chainId)
            val notif = response.optJSONObject("callNotification") ?: response
            val offerSdp = notif.optJSONObject("mediaContent")?.optString("blob", "")?.ifBlank { null }
            val links =
                TrouterCallEventParser.stringLinks(response.optJSONObject("links")) +
                    TrouterCallEventParser.stringLinks(notif.optJSONObject("links"))
            val convOutput = response.optJSONArray("additionalActionResponses")?.optJSONObject(0)?.optJSONObject("output")
            val conversation = convOutput?.let { runCatching { parseConversation(it) }.getOrNull() }
            return AttachedCall(offerSdp = offerSdp, links = links, conversation = conversation)
        }

        suspend fun sendRinging(
            progressUrl: String,
            from: LocalParticipant,
            chainId: String,
        ) {
            val body =
                JSONObject().put(
                    "callProgress",
                    JSONObject()
                        .put("sender", from.toJson())
                        .put("status", "ringing")
                        .put("phrase", "ringing"),
                )
            postJson(progressUrl, body, chainId)
        }

        suspend fun acceptIncoming(
            acceptanceUrl: String,
            from: LocalParticipant,
            answerSdp: String,
            mediaLegId: String,
            callbacks: CallbackLinks,
            modalities: List<String> = listOf("Audio"),
            chainId: String,
        ): Map<String, String> {
            val body =
                JSONObject().put(
                    "callAcceptance",
                    JSONObject()
                        .put("acceptedBy", from.toJson())
                        .put("acceptedCallModalities", JSONArray(modalities))
                        .put("endpointCapabilities", ENDPOINT_CAPABILITIES)
                        .put("clientEndpointCapabilities", CLIENT_ENDPOINT_CAPABILITIES)
                        .put("links", buildAcceptanceLinks(callbacks))
                        .put("clientContentForMediaController", buildMediaControllerLinks(callbacks))
                        .put("mediaContent", buildMediaContent(answerSdp, mediaLegId, withDescriptions = false))
                        .put(
                            "pstnContent",
                            JSONObject()
                                .put("emergencyCallCountry", "")
                                .put("platformName", PLATFORM_NAME)
                                .put("publicApiCall", false),
                        ).put("callKeepAliveInterval", JSONObject.NULL),
                )
            val response = postJson(acceptanceUrl, body, chainId)
            return TrouterCallEventParser.stringLinks(
                response.optJSONObject("callAcceptanceAcknowledgement")?.optJSONObject("links"),
            )
        }

        suspend fun declineIncoming(
            callLegUrl: String,
            chainId: String,
        ) {
            val body =
                JSONObject().put(
                    "callEnd",
                    JSONObject()
                        .put("code", DECLINE_CODE)
                        .put("subCode", 0)
                        .put("phrase", "CallEndReasonLocalUserInitiated")
                        .put("resultCategories", JSONArray().put("Success")),
                )
            deleteJson(callLegUrl, body, chainId)
        }

        suspend fun endCallLeg(
            callLegUrl: String,
            chainId: String,
        ) {
            val body =
                JSONObject().put(
                    "callEnd",
                    JSONObject()
                        .put("code", 0)
                        .put("subCode", 0)
                        .put("phrase", "CallEndReasonLocalUserInitiated")
                        .put("resultCategories", JSONArray().put("Success")),
                )
            deleteJson(callLegUrl, body, chainId)
        }

        suspend fun leaveConversation(
            conversation: SignalingConversation,
            from: LocalParticipant,
            cancel: Boolean,
            chainId: String,
        ) {
            val leaveUrl = conversation.links["leave"] ?: return
            val callEnd =
                if (cancel) {
                    JSONObject()
                        .put("code", CANCEL_CODE)
                        .put("subCode", 0)
                        .put("phrase", "CallEndReasonLocalUserInitiated")
                } else {
                    JSONObject()
                        .put("code", 0)
                        .put("subCode", 0)
                        .put("phrase", "CallEndReasonLocalUserInitiated")
                        .put("resultCategories", JSONArray().put("Success"))
                }
            val body =
                JSONObject()
                    .put("participants", JSONObject().put("from", from.toJson()))
                    .put(
                        "conversationTransactionEnd",
                        JSONObject()
                            .put("reason", "noError")
                            .put("code", 0)
                            .put("phrase", "ConversationEndNoModalityConnected"),
                    ).put("callTransactionEnd", callEnd)
            postJson(leaveUrl, body, chainId)
        }

        suspend fun updateMuted(
            conversation: SignalingConversation,
            from: LocalParticipant,
            muted: Boolean,
            chainId: String,
        ) {
            val url = conversation.links["updateEndpointState"] ?: return
            val seq = ++endpointStateSeq
            val body =
                JSONObject()
                    .put("from", from.toJson())
                    .put(
                        "endpointState",
                        JSONObject()
                            .put("endpointStateSequenceNumber", seq)
                            .put(
                                "endpointProperties",
                                JSONObject().put(
                                    "additionalEndpointProperties",
                                    JSONObject().put("infoShownInReportMode", "FullInformation"),
                                ),
                            ).put("state", JSONObject().put("isMuted", muted)),
                    )
            postJson(url, body, chainId)
        }

        suspend fun keepCallAlive(
            callLegUrl: String,
            chainId: String,
        ) {
            postJson(callLegUrl, JSONObject().put("callParticipantUpdate", JSONObject()), chainId)
        }

        suspend fun updateMediaDescriptions(
            url: String,
            mid: String,
            sending: Boolean,
            requestId: Int,
            chainId: String,
        ) {
            val desc =
                JSONObject()
                    .put("mid", mid)
                    .put("direction", if (sending) "sendrecv" else "recvonly")
                    .apply { if (sending) put("label", "main-video") }
            val body =
                JSONObject().put(
                    "UpdateMediaDescriptions",
                    JSONObject().put(
                        "mediaDescriptions",
                        JSONObject()
                            .put("descriptions", JSONArray().put(desc))
                            .put("requestId", requestId),
                    ),
                )
            postJson(url, body, chainId)
        }

        suspend fun subscribeVideoSource(
            url: String,
            mid: String,
            streamMsid: Long,
            sourceId: Long?,
            isScreenShare: Boolean,
            sequenceNumber: Long,
            chainId: String,
        ) {
            val maxFs = if (isScreenShare) 8160 else 3600
            val maxMbps = if (isScreenShare) 135_000 else 108_000
            val maxFps = if (isScreenShare) 1500 else 3000
            val control =
                JSONObject().put(
                    "controlVideoStreaming",
                    JSONObject()
                        .put("sequenceNumber", sequenceNumber)
                        .put(
                            "controlInfo",
                            JSONObject()
                                .put("sourceId", sourceId ?: -1L)
                                .put("streamMsid", streamMsid)
                                .put(
                                    "fmtParams",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("max-fs", maxFs)
                                            .put("max-mbps", maxMbps)
                                            .put("max-fps", maxFps)
                                            .put("profile-level-id", "64001f"),
                                    ),
                                ),
                        ),
                )
            val body =
                JSONObject().put(
                    "applyChannelParameters",
                    JSONObject().put(
                        "multiChannelParameter",
                        JSONObject()
                            .put("mids", JSONArray().put(mid))
                            .put("mediaParameter", control.toString()),
                    ),
                )
            postJson(url, body, chainId)
        }

        suspend fun renegotiateMedia(
            url: String,
            from: LocalParticipant,
            callbacks: CallbackLinks,
            offerSdp: String,
            mediaLegId: String,
            modalities: List<String>,
            direct: Boolean,
            chainId: String,
        ) {
            val content =
                buildMediaContent(
                    sdp = offerSdp,
                    mediaLegId = mediaLegId,
                    withDescriptions = !direct,
                    direct = direct,
                ).put("newOffer", true)
            val body =
                JSONObject().put(
                    "mediaNegotiation",
                    JSONObject()
                        .put("callModalities", JSONArray(modalities))
                        .put("sender", from.toJson())
                        .put(
                            "links",
                            JSONObject()
                                .put("mediaAnswer", callbacks.call("mediaAnswer"))
                                .put("rejection", callbacks.call("rejection")),
                        ).put("mediaContent", content),
                )
            postJson(url, body, chainId)
        }

        companion object {
            const val EPCONV_URL = "https://api-emea.flightproxy.teams.microsoft.com/api/v2/epconv"
            const val ECHO_BOT_MRI = "28:cf28171e-fcfd-47e4-a1d6-79460b0b3ca0"
            const val ADMIT_LINK = "admit"
            private const val FLIGHTPROXY_EP = "https://api.flightproxy.teams.microsoft.com/api/v2/ep"
            private const val SDP_CONTENT_TYPE = "application/sdp-ngc-1.0"
            private const val ENDPOINT_CAPABILITIES = 73463L
            private const val CLIENT_ENDPOINT_CAPABILITIES = 47150826L
            private const val CANCEL_CODE = 487
            private const val DECLINE_CODE = 603
            private const val CLIENT_HEADER =
                "SkypeSpaces/1415/26091712213/os=android; deviceType=phone; browser=chrome; browserVer=155.0.0.0/TsCallingVersion=2026.36.01.5"
            private const val PLATFORM_NAME =
                "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/155.0.0.0 Mobile Safari/537.36"

            private val CONVERSATION_LINK_NAMES =
                listOf(
                    "conversationEnd",
                    "conversationUpdate",
                    "localParticipantUpdate",
                    "addParticipantSuccess",
                    "addParticipantFailure",
                    "addModalitySuccess",
                    "addModalityFailure",
                    "confirmUnmute",
                    "receiveMessage",
                    "contentSharingUpdate",
                    "contentSharingEnd",
                )
            private val SUBSCRIBE_LINK_NAMES =
                listOf(
                    "conversationEnd",
                    "conversationUpdate",
                    "localParticipantUpdate",
                    "addParticipantSuccess",
                    "addParticipantFailure",
                    "receiveMessage",
                )
            private val CALL_LINK_NAMES = listOf("progress", "mediaAnswer", "acceptance", "redirection", "end")
            private val ACCEPTANCE_LINK_NAMES =
                listOf(
                    "mediaRenegotiation",
                    "transfer",
                    "replacement",
                    "balanceUpdate",
                    "retargetCompletion",
                    "controlVideoStreaming",
                    "updateMediaDescriptions",
                )

            internal fun buildAdmitBody(
                from: LocalParticipant,
                person: CallParticipant,
                callbacks: CallbackLinks,
            ): JSONObject =
                JSONObject()
                    .put(
                        "participants",
                        JSONObject()
                            .put("from", from.toJson())
                            .put("to", JSONArray().put(JSONObject().put("id", person.mri).put("displayName", person.displayName))),
                    ).put(
                        "links",
                        JSONObject()
                            .put("admitSuccess", callbacks.conversation("admitParticipantSuccess"))
                            .put("admitFailure", callbacks.conversation("admitParticipantFailure")),
                    ).put("debugContent", JSONObject().put("causeId", UUID.randomUUID().toString()))

            /** Routes `*.skype.com` backend links through `api.flightproxy.teams.microsoft.com/api/v2/ep/`. */
            internal fun routedUrl(url: String): String {
                val parsed = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid signaling URL")
                require(parsed.isHttps && parsed.port == 443) { "Refusing non-HTTPS signaling URL" }
                val host = parsed.host.lowercase()
                if (host.endsWith(".skype.com")) {
                    val pathAndQuery =
                        buildString {
                            append(parsed.encodedPath)
                            parsed.encodedQuery?.let { append("?").append(it) }
                        }
                    return "$FLIGHTPROXY_EP/$host$pathAndQuery"
                }
                require(host == "teams.microsoft.com" || host.endsWith(".teams.microsoft.com")) {
                    "Refusing signaling URL for untrusted host: $host"
                }
                return url
            }

            fun oneToOneThread(
                ownObjectId: String,
                peerMri: String,
            ): String? {
                val peer = peerMri.removePrefix("8:orgid:")
                if (peer == peerMri) return null
                val (a, b) = if (ownObjectId <= peer) ownObjectId to peer else peer to ownObjectId
                return "19:${a}_$b@unq.gbl.spaces"
            }

            private fun buildEndpointState(): JSONObject =
                JSONObject()
                    .put("endpointStateSequenceNumber", 2)
                    .put(
                        "endpointProperties",
                        JSONObject().put(
                            "additionalEndpointProperties",
                            JSONObject().put("infoShownInReportMode", "FullInformation"),
                        ),
                    )

            private fun buildConversationProperties(): JSONObject =
                JSONObject()
                    .put("allowConversationWithoutHost", true)
                    .put("enableGroupCallEventMessages", true)
                    .put("enableGroupCallUpgradeMessage", false)
                    .put("enableGroupCallMeetupGeneration", false)

            private fun buildSubscribeRequest(callbacks: CallbackLinks): JSONObject =
                JSONObject()
                    .put(
                        "roster",
                        JSONObject()
                            .put("type", "Delta")
                            .put("rosterUpdate", callbacks.conversation("rosterUpdate")),
                    ).put("properties", buildConversationProperties())
                    .put(
                        "links",
                        JSONObject().apply {
                            SUBSCRIBE_LINK_NAMES.forEach { put(it, callbacks.conversation(it)) }
                        },
                    )

            private fun buildMediaContent(
                sdp: String,
                mediaLegId: String,
                withDescriptions: Boolean,
                direct: Boolean = false,
            ): JSONObject =
                JSONObject().apply {
                    put("contentType", SDP_CONTENT_TYPE)
                    put("blob", sdp)
                    put("clientLocation", "DE")
                    put("mediaLegId", mediaLegId)
                    if (withDescriptions) {
                        put("mediaDescriptions", JSONObject().put("descriptions", JSONArray()).put("requestId", 1))
                    }
                    if (direct) {
                        put("requiredFeatures", "nonByPass")
                    }
                }

            private fun buildMediaControllerLinks(callbacks: CallbackLinks): JSONObject =
                JSONObject()
                    .put("controlVideoStreaming", callbacks.call("controlVideoStreaming"))
                    .put("csrcInfo", callbacks.call("csrcInfo"))

            private fun buildAcceptanceLinks(callbacks: CallbackLinks): JSONObject =
                JSONObject().apply {
                    ACCEPTANCE_LINK_NAMES.forEach { put(it, callbacks.call(it)) }
                }

            internal fun buildEpconvBody(
                from: LocalParticipant,
                offerSdp: String,
                mediaLegId: String,
                callbacks: CallbackLinks,
                target: InviteTarget,
                modalities: List<String>,
                direct: Boolean,
            ): JSONObject {
                val isDirect = direct && target.isOneToOne
                val toArr =
                    JSONArray().apply {
                        if (target is InviteTarget.People) {
                            target.callees.forEach { callee ->
                                put(JSONObject().put("id", callee.mri).put("displayName", callee.displayName))
                            }
                        }
                    }
                val convReq =
                    JSONObject()
                        .put("conversationType", JSONObject.NULL)
                        .put("subject", JSONObject.NULL)
                        .put("suppressDialout", toArr.length() == 0)
                        .put(
                            "roster",
                            JSONObject()
                                .put("type", "Delta")
                                .put("rosterUpdate", callbacks.conversation("rosterUpdate")),
                        ).put("properties", buildConversationProperties())
                        .put(
                            "links",
                            JSONObject().apply {
                                CONVERSATION_LINK_NAMES.forEach { put(it, callbacks.conversation(it)) }
                            },
                        )
                if (target is InviteTarget.Echo) {
                    convReq.put("scenario", "UserInitiatedTestCall")
                }

                val groupChat: Any =
                    when {
                        isDirect -> JSONObject.NULL
                        target is InviteTarget.Echo -> JSONObject.NULL
                        target is InviteTarget.People ->
                            JSONObject().put("threadId", target.threadId).put("messageId", JSONObject.NULL)
                        target is InviteTarget.Meeting ->
                            JSONObject()
                                .put("threadId", target.target.threadId)
                                .put("messageId", target.target.messageId)
                        else -> JSONObject.NULL
                    }
                val meetingInfo: Any =
                    if (target is InviteTarget.Meeting) {
                        JSONObject()
                            .put("tenantId", target.target.tenantId)
                            .put("organizerId", target.target.organizerId)
                    } else {
                        JSONObject.NULL
                    }
                val meetingData: Any =
                    (target as? InviteTarget.Meeting)?.target?.meetingData ?: JSONObject.NULL

                return JSONObject()
                    .put("conversationRequest", convReq)
                    .put("contentSharing", JSONObject.NULL)
                    .put("participants", JSONObject().put("from", from.toJson()).put("to", toArr))
                    .put("capabilities", JSONObject.NULL)
                    .put("endpointCapabilities", ENDPOINT_CAPABILITIES)
                    .put("clientEndpointCapabilities", CLIENT_ENDPOINT_CAPABILITIES)
                    .put("endpointMetadata", JSONObject().put("holographicCapabilities", 3))
                    .put("groupContext", JSONObject.NULL)
                    .put("groupChat", groupChat)
                    .put("meetingInfo", meetingInfo)
                    .put("meetingData", meetingData)
                    .put("endpointState", buildEndpointState())
                    .put(
                        "callInvitation",
                        JSONObject()
                            .put("callModalities", JSONArray(modalities))
                            .put("replaces", JSONObject.NULL)
                            .put("transferor", JSONObject.NULL)
                            .put("clientTransferContext", JSONObject.NULL)
                            .put("customContext", JSONObject.NULL)
                            .put(
                                "links",
                                JSONObject().apply {
                                    CALL_LINK_NAMES.forEach { put(it, callbacks.call(it)) }
                                },
                            ).put("clientContentForMediaController", buildMediaControllerLinks(callbacks))
                            .put(
                                "pstnContent",
                                JSONObject()
                                    .put("emergencyCallCountry", "")
                                    .put("platformName", PLATFORM_NAME)
                                    .put("publicApiCall", false),
                            ).put("emergencyContent", JSONObject.NULL)
                            .put(
                                "mediaContent",
                                buildMediaContent(
                                    sdp = offerSdp,
                                    mediaLegId = mediaLegId,
                                    withDescriptions = !isDirect,
                                    direct = isDirect,
                                ),
                            ),
                    )
            }

            private fun parseConversation(body: JSONObject): SignalingConversation {
                val controller =
                    body.optString("conversationController", "").ifBlank {
                        throw IllegalStateException("Signaling answer missing conversationController")
                    }
                val links = TrouterCallEventParser.stringLinks(body.optJSONObject("links"))
                val chatThread =
                    body
                        .optJSONObject("activeModalities")
                        ?.optJSONObject("groupChat")
                        ?.optString("threadId", "")
                        ?.ifBlank { null }
                return SignalingConversation(
                    controller = controller,
                    links = links,
                    chatThread = chatThread,
                    roster = body.optJSONObject("roster"),
                )
            }
        }
    }
