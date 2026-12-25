package com.squads.app.calling

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.squads.app.calling.media.AudioRoute
import com.squads.app.calling.media.AudioRouteManager
import com.squads.app.calling.media.CallStats
import com.squads.app.calling.media.PreparedOffer
import com.squads.app.calling.media.WebRtcCallManager
import com.squads.app.calling.service.CallForegroundService
import com.squads.app.calling.service.CallNotificationManager
import com.squads.app.calling.signaling.CallCallbackEvent
import com.squads.app.calling.signaling.CallParticipant
import com.squads.app.calling.signaling.CallbackLinks
import com.squads.app.calling.signaling.Callee
import com.squads.app.calling.signaling.FlightProxySignaling
import com.squads.app.calling.signaling.IncomingCallNotification
import com.squads.app.calling.signaling.InviteTarget
import com.squads.app.calling.signaling.LocalParticipant
import com.squads.app.calling.signaling.MeetingUrlParser
import com.squads.app.calling.signaling.ParsedMeetingUrl
import com.squads.app.calling.signaling.SignalingConversation
import com.squads.app.calling.signaling.TeamsRelayClient
import com.squads.app.calling.signaling.TrouterCallEventParser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.PeerConnection
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class CallPhase {
    data object Idle : CallPhase()

    data class IncomingRinging(
        val callerName: String,
        val callerMri: String,
        val subtitle: String,
        val isVideo: Boolean,
    ) : CallPhase()

    data class Outgoing(
        val title: String,
        val status: String,
        val photoUserId: String? = null,
    ) : CallPhase()

    data class InLobby(
        val title: String,
    ) : CallPhase()

    data class Connected(
        val title: String,
        val connectedAtMs: Long,
        val photoUserId: String? = null,
        val iceConnected: Boolean = false,
    ) : CallPhase()

    data class Ended(
        val title: String,
        val reason: String,
    ) : CallPhase()
}

data class CallUiState(
    val phase: CallPhase = CallPhase.Idle,
    val recovering: Boolean = false,
    val isMuted: Boolean = false,
    val isCameraOn: Boolean = false,
    val isFrontCamera: Boolean = true,
    val isMinimized: Boolean = false,
    val isNearEar: Boolean = false,
    val activeRoute: AudioRoute = AudioRoute.EARPIECE,
    val availableRoutes: List<AudioRoute> = listOf(AudioRoute.EARPIECE, AudioRoute.SPEAKER),
    val participants: List<CallParticipant> = emptyList(),
    val canAdmit: Boolean = false,
    val subscribedRemoteMids: Set<String> = emptySet(),
    val callStats: CallStats = CallStats(),
)

@Singleton
class CallEngine
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val api: CallHost,
        private val telecom: TelecomBridge,
        private val notifications: CallNotificationManager,
        private val relayClient: TeamsRelayClient,
        private val signaling: FlightProxySignaling,
        private val webRtc: WebRtcCallManager,
        private val audioRoutes: AudioRouteManager,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        private val _uiState = MutableStateFlow(CallUiState())
        val uiState: StateFlow<CallUiState> = _uiState

        val localVideoTrack = webRtc.localVideo
        val remoteVideoStreams = webRtc.remoteVideos
        val eglContext get() = webRtc.sharedEglContext

        private val _errors = Channel<String>(Channel.BUFFERED)
        val errors = _errors.receiveAsFlow()
        private val _notices = Channel<String>(Channel.BUFFERED)
        val notices = _notices.receiveAsFlow()

        // Active call session state
        @Volatile internal var notificationSession: String? = null
            private set

        @Volatile private var activeCallId: String? = null
            set(value) {
                notificationSession = value?.let { UUID.randomUUID().toString() }
                field = value
            }

        @Synchronized internal fun applyNotificationAction(
            session: String?,
            action: String?,
        ) {
            if (session == null || session != notificationSession) return
            if (action == CallNotificationManager.ACTION_HANGUP) {
                hangUp()
                return
            }
            val state = _uiState.value
            if (state.phase !is CallPhase.Connected) return
            when (action) {
                CallNotificationManager.ACTION_MUTE -> if (!state.isMuted) toggleMute()
                CallNotificationManager.ACTION_UNMUTE -> if (state.isMuted) toggleMute()
                CallNotificationManager.ACTION_SPEAKER ->
                    if (AudioRoute.SPEAKER in
                        state.availableRoutes
                    ) {
                        selectAudioRoute(AudioRoute.SPEAKER)
                    }
                CallNotificationManager.ACTION_EARPIECE ->
                    if (AudioRoute.EARPIECE in
                        state.availableRoutes
                    ) {
                        selectAudioRoute(AudioRoute.EARPIECE)
                    }
            }
        }

        @Volatile private var meetingJoinId: String? = null
        private var joinDeadline: Job? = null

        private var allowSlowRetry = false

        @Volatile private var announceRejoin = false

        @Volatile private var mediaNetwork: Long? = null

        @Volatile private var retryMeeting: ParsedMeetingUrl? = null

        @Volatile private var probe: RecoveryProbe? = null
        private var activeChainId: String = ""
        private var activeTitle: String = ""
        private var activePhotoId: String? = null
        private var activeLocalParticipant: LocalParticipant? = null
        private var activeCallbacks: CallbackLinks? = null
        private var activeConversation: SignalingConversation? = null
        private var activePreparedOffer: PreparedOffer? = null
        private var activeCallLegUrl: String? = null
        private var activeMediaLinks: MutableMap<String, String> = mutableMapOf()
        private var streamIdsByMid: Map<String, Long> = emptyMap()
        private val subscribedSourcesByMid = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private var mediaDescReqId = 2
        private var videoSeqNum = 1L
        private var activeIncoming: IncomingCallNotification? = null
        private var activeIncomingOfferSdp: String? = null
        private var activeIncomingLinks: Map<String, String> = emptyMap()
        private var activeIsEcho = false
        private var echoBotAdded = false
        private var echoBotSeen = false
        private var activeIsOneToOne = false
        private var remotePeerSeen = false
        private var rosterMap: Map<String, CallParticipant> = emptyMap()
        private var keepAliveJob: Job? = null

        @Volatile private var health = MediaHealth()

        @Volatile private var restartJob: Job? = null

        @Volatile private var restartAnswer: CompletableDeferred<Unit>? = null

        @Volatile private var iceReady = false
        private val muteState = MicMute()
        private var statsJob: Job? = null
        private var clearEndedJob: Job? = null

        init {
            scope.launch {
                audioRoutes.activeRoute.collect { route ->
                    _uiState.update { it.copy(activeRoute = route) }
                }
            }
            scope.launch {
                audioRoutes.availableRoutes.collect { routes ->
                    _uiState.update { it.copy(availableRoutes = routes) }
                }
            }
            scope.launch {
                audioRoutes.isNearEar.collect { near ->
                    _uiState.update { it.copy(isNearEar = near) }
                }
            }
            scope.launch {
                api.events.collect { event ->
                    when (event) {
                        is CallEvent.CallCallback -> handleCallCallback(event)
                        is CallEvent.IncomingCallPush -> handleIncomingPush(event.rawBody)
                    }
                }
            }
        }

        // ─── Outgoing calls ──────────────────────────────────────────

        private fun registerSystemCall(
            incoming: Boolean,
            video: Boolean,
        ) {
            val id = activeCallId ?: return
            telecom.begin(
                activeTitle,
                incoming,
                video,
                answer = { if (activeCallId == id) acceptIncoming() },
                hangUp = { if (activeCallId == id) hangUp() },
                mute = { muted -> if (activeCallId == id) setMute(muted) },
            )
        }

        fun startEchoTestCall() {
            if (_uiState.value.phase !is CallPhase.Idle) return
            scope.launch {
                if (api.isDemoMode) {
                    runDemoCall("Echo / Sound Test Service")
                    return@launch
                }
                startOutgoingCall(
                    title = "Echo / Sound Test",
                    photoUserId = null,
                    isEcho = true,
                    targetFactory = { InviteTarget.Echo },
                    direct = false,
                )
            }
        }

        fun callUser(
            peerObjectId: String,
            displayName: String,
            chatId: String? = null,
            startWithVideo: Boolean = false,
        ) {
            if (_uiState.value.phase !is CallPhase.Idle) return
            scope.launch {
                if (api.isDemoMode) {
                    runDemoCall(displayName, peerObjectId)
                    return@launch
                }
                val peerMri = if (peerObjectId.startsWith("8:")) peerObjectId else "8:orgid:$peerObjectId"
                startOutgoingCall(
                    title = displayName,
                    photoUserId = peerObjectId.removePrefix("8:orgid:"),
                    isEcho = false,
                    startWithVideo = startWithVideo,
                    targetFactory = { myId ->
                        val thread =
                            chatId?.takeIf { it.isNotBlank() }
                                ?: FlightProxySignaling.oneToOneThread(myId, peerMri)
                                ?: ""
                        InviteTarget.People(
                            callees = listOf(Callee(mri = peerMri, displayName = displayName)),
                            threadId = thread,
                        )
                    },
                    direct = true,
                )
            }
        }

        fun joinMeeting(
            meetingUrl: String,
            title: String,
        ): Boolean {
            val parsed = MeetingUrlParser.parse(meetingUrl) ?: return false
            if (_uiState.value.phase !is CallPhase.Idle) return true
            scope.launch {
                if (api.isDemoMode) {
                    runDemoCall(title)
                    return@launch
                }
                joinTeamsMeeting(parsed, title)
            }
            return true
        }

        private suspend fun startOutgoingCall(
            title: String,
            photoUserId: String?,
            isEcho: Boolean,
            startWithVideo: Boolean = false,
            targetFactory: (myObjectId: String) -> InviteTarget,
            direct: Boolean,
        ) {
            clearEndedJob?.cancel()
            val callId = UUID.randomUUID().toString()
            val chainId = UUID.randomUUID().toString()
            activeCallId = callId
            activeChainId = chainId
            activeTitle = title
            activePhotoId = photoUserId
            activeIsEcho = isEcho
            echoBotAdded = false
            echoBotSeen = false
            activeIsOneToOne = direct
            remotePeerSeen = false
            activeMediaLinks.clear()
            streamIdsByMid = emptyMap()
            subscribedSourcesByMid.clear()
            rosterMap = emptyMap()

            _uiState.value =
                CallUiState(
                    phase = CallPhase.Outgoing(title = title, status = "Connecting…", photoUserId = photoUserId),
                    isMuted = false,
                    isCameraOn = startWithVideo,
                    isMinimized = false,
                    activeRoute = audioRoutes.activeRoute.value,
                    availableRoutes = audioRoutes.availableRoutes.value,
                )
            CallForegroundService.updateOngoing(context, notificationSession, title, "Connecting…")

            try {
                val surl = ensureTrouterSurl(callId) ?: return
                val me = api.getMe()
                val localParticipant =
                    LocalParticipant(
                        mri = "8:orgid:${me.id}",
                        displayName = me.displayName,
                        endpointId = api.currentEpid,
                    )
                if (activeCallId != callId) return
                val callbacks = CallbackLinks(surl, callId)
                activeLocalParticipant = localParticipant
                activeCallbacks = callbacks

                val relayGrant = relayClient.getRelayGrant()
                if (activeCallId != callId) return
                registerSystemCall(false, startWithVideo)
                audioRoutes.start(defaultSpeaker = startWithVideo)
                val includeVideo = !isEcho
                webRtc.openSession(relayGrant, includeVideoLines = includeVideo, muted = { _uiState.value.isMuted }) { iceState ->
                    if (activeCallId == callId) onIceStateChanged(iceState)
                }
                if (startWithVideo) {
                    val started = webRtc.startCamera(frontFacing = true)
                    _uiState.value = _uiState.value.copy(isCameraOn = started, isFrontCamera = true)
                }

                if (activeCallId != callId) return
                val target = targetFactory(me.id)
                val preparedOffer =
                    webRtc.createLocalOffer(
                        waitForCandidates = direct && target.isOneToOne,
                        includeVideoLines = includeVideo,
                    )
                if (activeCallId != callId) return
                activePreparedOffer = preparedOffer

                val modalities = if (startWithVideo) listOf("Audio", "Video") else listOf("Audio")
                val conv =
                    signaling.createConversation(
                        from = localParticipant,
                        offerSdp = preparedOffer.teamsSdp,
                        mediaLegId = UUID.randomUUID().toString(),
                        callbacks = callbacks,
                        target = target,
                        modalities = modalities,
                        direct = direct,
                        chainId = chainId,
                    )
                if (activeCallId != callId) return
                activeConversation = conv
                conv.roster?.let { updateRoster(it) }

                if (activeCallId == callId && _uiState.value.phase is CallPhase.Outgoing) {
                    val status = if (isEcho) "Connecting to Echo Bot…" else "Calling…"
                    _uiState.value =
                        _uiState.value.copy(
                            phase = CallPhase.Outgoing(title = title, status = status, photoUserId = photoUserId),
                        )
                    CallForegroundService.updateOngoing(context, notificationSession, title, status)
                }
            } catch (e: Exception) {
                if (activeCallId != callId) return
                Log.e(TAG, "Outgoing call failed", e)
                _errors.trySend("Call failed. Please try again.")
                finishCall("Call failed", callId)
            }
        }

        private suspend fun joinTeamsMeeting(
            parsed: ParsedMeetingUrl,
            title: String,
            closePrevious: (suspend () -> Unit)? = null,
        ) {
            val retry = closePrevious != null
            allowSlowRetry = !retry
            announceRejoin = retry
            retryMeeting = parsed
            mediaNetwork = api.validatedNetwork
            if (retry) muteState.toggleLocal()
            clearEndedJob?.cancel()
            val callId = UUID.randomUUID().toString()
            val chainId = UUID.randomUUID().toString()
            activeCallId = callId
            meetingJoinId = callId
            activeChainId = chainId
            activeTitle = title
            activePhotoId = null
            activeIsEcho = false
            echoBotAdded = false
            echoBotSeen = false
            activeIsOneToOne = false
            remotePeerSeen = false
            activeMediaLinks.clear()
            streamIdsByMid = emptyMap()
            subscribedSourcesByMid.clear()
            rosterMap = emptyMap()

            _uiState.value =
                CallUiState(
                    phase = CallPhase.Outgoing(title = title, status = if (retry) "Rejoining meeting…" else "Joining meeting…"),
                    isMuted = retry,
                    activeRoute = audioRoutes.activeRoute.value,
                    availableRoutes = audioRoutes.availableRoutes.value,
                )
            CallForegroundService.updateOngoing(context, notificationSession, title, "Joining meeting…")

            try {
                if (closePrevious != null) {
                    Log.i(TAG, "Closing previous meeting session")
                    closePrevious()
                    if (activeCallId != callId) return
                    Log.i(TAG, "Previous cleanup complete; starting new subscription")
                }
                val surl = ensureTrouterSurl(callId) ?: return
                val me = api.getMe()
                val localParticipant =
                    LocalParticipant(
                        mri = "8:orgid:${me.id}",
                        displayName = me.displayName,
                        endpointId = api.currentEpid,
                    )
                if (activeCallId != callId) return
                val callbacks = CallbackLinks(surl, callId)
                activeLocalParticipant = localParticipant
                activeCallbacks = callbacks

                val (target, subscribed) =
                    when (parsed) {
                        is ParsedMeetingUrl.Direct -> {
                            val sub = signaling.subscribeMeeting(localParticipant, callbacks, parsed.target, chainId)
                            parsed.target to sub
                        }
                        is ParsedMeetingUrl.ByCode -> {
                            signaling.resolveMeetingByCode(
                                from = localParticipant,
                                callbacks = callbacks,
                                meetingCode = parsed.meetingCode,
                                passcode = parsed.passcode,
                                meetingUrl = parsed.meetingUrl,
                                chainId = chainId,
                            )
                        }
                    }
                if (activeCallId != callId) return
                if (retry) Log.i(TAG, "Rejoin subscription accepted")
                activeConversation = subscribed
                subscribed.roster?.let { updateRoster(it) }

                val relayGrant = relayClient.getRelayGrant()
                if (activeCallId != callId) return
                registerSystemCall(false, false)
                audioRoutes.start(defaultSpeaker = true)
                webRtc.openSession(relayGrant, includeVideoLines = true, muted = { _uiState.value.isMuted }) { iceState ->
                    if (activeCallId == callId) onIceStateChanged(iceState)
                }

                val preparedOffer = webRtc.createLocalOffer(waitForCandidates = false, includeVideoLines = true)
                if (activeCallId != callId) return
                activePreparedOffer = preparedOffer

                if (retry) Log.i(TAG, "Posting rejoin offer")
                val joined =
                    signaling.joinMeeting(
                        subscribed = subscribed,
                        from = localParticipant,
                        offerSdp = preparedOffer.teamsSdp,
                        mediaLegId = UUID.randomUUID().toString(),
                        callbacks = callbacks,
                        meeting = target,
                        modalities = listOf("Audio", "Video"),
                        chainId = chainId,
                    )
                if (activeCallId != callId) return
                Log.i(TAG, "joinMeeting posted OK")
                activeConversation = joined
                joined.roster?.let { updateRoster(it) }
            } catch (e: Exception) {
                if (activeCallId != callId) return
                Log.e(TAG, "Join meeting failed", e)
                _errors.trySend("Could not join meeting. Please try again.")
                finishCall("Could not join meeting", callId)
            }
        }

        // ─── Incoming calls ──────────────────────────────────────────

        private suspend fun handleIncomingPush(rawBody: String) {
            val notif = TrouterCallEventParser.decodeIncomingCallPush(rawBody) ?: return
            if (_uiState.value.phase !is CallPhase.Idle) {
                Log.d(TAG, "Ignoring incoming call while busy: ${notif.callId}")
                return
            }

            clearEndedJob?.cancel()
            val chainId = UUID.randomUUID().toString()
            activeCallId = notif.callId
            activeChainId = chainId
            activeIncoming = notif
            activeTitle = notif.subject ?: notif.callerName
            activePhotoId = notif.callerMri.removePrefix("8:orgid:")
            activeIsEcho = false
            echoBotSeen = false
            activeIsOneToOne = !notif.isMultiParty
            remotePeerSeen = false
            rosterMap = emptyMap()

            val subtitle = if (notif.isVideo) "Incoming video call (audio)" else "Incoming Teams call"
            _uiState.value =
                CallUiState(
                    phase =
                        CallPhase.IncomingRinging(
                            callerName = activeTitle,
                            callerMri = notif.callerMri,
                            subtitle = subtitle,
                            isVideo = notif.isVideo,
                        ),
                    isMinimized = false,
                    activeRoute = audioRoutes.activeRoute.value,
                    availableRoutes = audioRoutes.availableRoutes.value,
                )

            try {
                val surl = ensureTrouterSurl(notif.callId) ?: return
                val me = api.getMe()
                val localParticipant =
                    LocalParticipant(
                        mri = "8:orgid:${me.id}",
                        displayName = me.displayName,
                        endpointId = api.currentEpid,
                        participantId = notif.participantId.ifBlank { UUID.randomUUID().toString() },
                    )
                if (activeCallId != notif.callId) return
                val callbacks = CallbackLinks(surl, notif.callId)
                activeLocalParticipant = localParticipant
                activeCallbacks = callbacks

                val attachUrl = requireNotNull(notif.links["attach"])
                val attached =
                    signaling.attachIncoming(
                        attachUrl = attachUrl,
                        from = localParticipant,
                        callbacks = callbacks,
                        controller = notif.conversationController,
                        needsMedia = notif.offerSdp == null,
                        chainId = chainId,
                    )
                if (activeCallId != notif.callId) return
                activeIncomingOfferSdp = attached.offerSdp ?: notif.offerSdp
                activeIncomingLinks = notif.links + attached.links
                activeCallLegUrl = activeIncomingLinks["callLeg"]
                activeConversation = attached.conversation
                notifications.showIncoming(activeTitle, subtitle)
                if (hasMicPermission()) registerSystemCall(true, false)
                attached.conversation?.roster?.let { updateRoster(it) }

                activeIncomingLinks["progress"]?.let { progressUrl ->
                    runCatching { signaling.sendRinging(progressUrl, localParticipant, chainId) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Attach incoming call failed", e)
                if (activeCallId == notif.callId) finishCall("Could not attach call", notif.callId)
            }
        }

        private fun hasMicPermission() =
            context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

        @Synchronized fun acceptIncoming() {
            if (!hasMicPermission()) {
                _errors.trySend("Open Squads and allow microphone access to answer")
                return
            }
            val phase = _uiState.value.phase
            if (phase !is CallPhase.IncomingRinging) return
            val offerSdp = activeIncomingOfferSdp
            val acceptanceUrl = activeIncomingLinks["acceptance"]
            val localParticipant = activeLocalParticipant
            val callbacks = activeCallbacks
            if (offerSdp == null || acceptanceUrl == null || localParticipant == null || callbacks == null) {
                _errors.trySend("Incoming call is still attaching, please retry")
                return
            }

            val incomingId = activeCallId ?: return
            _uiState.value =
                _uiState.value.copy(
                    phase = CallPhase.Outgoing(title = activeTitle, status = "Connecting…", photoUserId = activePhotoId),
                )
            scope.launch {
                if (activeCallId != incomingId) return@launch
                notifications.dismissIncoming()
                CallForegroundService.updateOngoing(context, notificationSession, activeTitle, "Connecting…")

                try {
                    val relayGrant = relayClient.getRelayGrant()
                    if (activeCallId != incomingId) return@launch
                    audioRoutes.start(defaultSpeaker = false)
                    webRtc.openSession(relayGrant, includeVideoLines = false, muted = { _uiState.value.isMuted }) { iceState ->
                        if (activeCallId == incomingId) onIceStateChanged(iceState)
                    }

                    val answerTeamsSdp = webRtc.acceptRemoteOffer(offerSdp)
                    if (activeCallId != incomingId) return@launch
                    val ackLinks =
                        signaling.acceptIncoming(
                            acceptanceUrl = acceptanceUrl,
                            from = localParticipant,
                            answerSdp = answerTeamsSdp,
                            mediaLegId = UUID.randomUUID().toString(),
                            callbacks = callbacks,
                            modalities = listOf("Audio"),
                            chainId = activeChainId,
                        )
                    if (activeCallId != incomingId) return@launch
                    activeMediaLinks.putAll(activeIncomingLinks)
                    activeMediaLinks.putAll(ackLinks)
                    ackLinks["callLeg"]?.let { activeCallLegUrl = it }

                    val connectedAt = System.currentTimeMillis()
                    _uiState.value =
                        _uiState.value.copy(
                            phase =
                                CallPhase.Connected(
                                    title = activeTitle,
                                    connectedAtMs = connectedAt,
                                    photoUserId = activePhotoId,
                                ),
                        )
                    CallForegroundService.updateOngoing(context, notificationSession, activeTitle, "In call", connectedAt)
                    startKeepAlive(30L)
                    startStatsLogging()
                    activeConversation?.let { conv ->
                        runCatching { signaling.updateMuted(conv, localParticipant, _uiState.value.isMuted, activeChainId) }
                    }
                } catch (e: Exception) {
                    if (activeCallId != incomingId) return@launch
                    Log.e(TAG, "Accept incoming failed", e)
                    _errors.trySend("Failed to answer. Please try again.")
                    finishCall("Could not answer", incomingId)
                }
            }
        }

        @Synchronized fun declineIncoming() {
            val phase = _uiState.value.phase
            if (phase !is CallPhase.IncomingRinging) return
            val callLeg = activeCallLegUrl ?: activeIncomingLinks["callLeg"]
            val chainId = activeChainId
            endLocally("Declined")
            scope.launch {
                if (callLeg != null) {
                    runCatching { signaling.declineIncoming(callLeg, chainId) }
                }
            }
        }

        // ─── Trouter callbacks ───────────────────────────────────────

        // A running meeting can retire the preliminary subscription before the join answer arrives.
        @Synchronized private fun deferSubscriptionEnd(
            id: String,
            codes: Map<String, Int>,
        ): Boolean {
            if (activeCallId != id) return true
            if (!isMeetingHandoff(codes, meetingJoinId == id, _uiState.value.phase is CallPhase.Outgoing)) return false
            if (joinDeadline == null) {
                Log.i(TAG, "Waiting for active meeting answer")
                joinDeadline =
                    scope.launch {
                        delay(30_000)
                        synchronized(this@CallEngine) {
                            if (activeCallId == id && _uiState.value.phase is CallPhase.Outgoing) {
                                _errors.trySend("Teams did not confirm the meeting. Please try again.")
                                hangUp()
                            }
                        }
                    }
            }
            return true
        }

        private suspend fun handleCallCallback(cb: CallEvent.CallCallback) {
            val json =
                try {
                    TrouterCallEventParser.decodeCallbackBody(cb.body, cb.contentEncoding)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to decode call callback body: ${e.message}")
                    return
                }
            val (callId, event) = TrouterCallEventParser.classifyCallback(cb.url, json) ?: return
            if (callId != activeCallId) return

            Log.d(TAG, "Call event: ${event.javaClass.simpleName}")
            when (event) {
                is CallCallbackEvent.Progress -> {
                    if (event.status == "ringing" && _uiState.value.phase is CallPhase.Outgoing) {
                        _uiState.value =
                            _uiState.value.copy(
                                phase = CallPhase.Outgoing(title = activeTitle, status = "Ringing…", photoUserId = activePhotoId),
                            )
                        CallForegroundService.updateOngoing(context, notificationSession, activeTitle, "Ringing…")
                    }
                }
                is CallCallbackEvent.Acceptance -> handleAcceptance(callId, event)
                is CallCallbackEvent.MediaAnswer -> {
                    val prepared = activePreparedOffer ?: return
                    event.links["callLeg"]?.let { activeCallLegUrl = it }
                    val pending = restartAnswer
                    runCatching { webRtc.applyRemoteAnswer(event.sdp, prepared) }
                        .onSuccess { ids ->
                            if (activeCallId != callId) return
                            if (ids.isNotEmpty()) streamIdsByMid = ids
                            pending?.complete(Unit)
                            subscribedSourcesByMid.clear()
                            syncRemoteVideoSubscriptions()
                        }.onFailure { pending?.completeExceptionally(it) }
                }
                is CallCallbackEvent.MediaRenegotiation -> handleRenegotiation(event)
                is CallCallbackEvent.MediaAcknowledgement -> {
                    event.links["callLeg"]?.let { activeCallLegUrl = it }
                }
                is CallCallbackEvent.RosterUpdate -> updateRoster(event.body)
                is CallCallbackEvent.ConversationUpdate -> {
                    event.body.optJSONObject("roster")?.let { updateRoster(it) }
                }
                CallCallbackEvent.AdmitFailed -> {
                    Log.w(TAG, "Teams refused to admit")
                    _errors.trySend(ADMIT_ERROR)
                }
                is CallCallbackEvent.CallEnded -> {
                    val reason = if (event.phrase.isNotBlank()) event.phrase else "Call ended"
                    finishCall(reason, callId)
                }
                CallCallbackEvent.ConversationEnd -> {
                    val codes = TrouterCallEventParser.endCodes(json)
                    Log.i(TAG, "ConversationEnd outgoing=${_uiState.value.phase is CallPhase.Outgoing} codes=$codes")
                    synchronized(this) {
                        if (deferSubscriptionEnd(callId, codes)) return
                        if (_uiState.value.phase is CallPhase.Outgoing) {
                            _errors.trySend("Teams ended the connection before you could join. Please try again.")
                        }
                        finishCall("Meeting ended", callId)
                    }
                }
                is CallCallbackEvent.Other -> Unit
            }
        }

        private suspend fun handleAcceptance(
            id: String,
            acc: CallCallbackEvent.Acceptance,
        ) {
            if (activeCallId != id) return
            activeMediaLinks.putAll(acc.links)
            acc.links["callLeg"]?.let { activeCallLegUrl = it }
            val prepared = activePreparedOffer
            val callbacks = activeCallbacks

            if (acc.inLobby) {
                _uiState.value = _uiState.value.copy(phase = CallPhase.InLobby(title = activeTitle))
                CallForegroundService.updateOngoing(context, notificationSession, activeTitle, "Waiting in lobby…")
                return
            }

            try {
                if (prepared != null) {
                    val ids = webRtc.applyRemoteAnswer(acc.sdp, prepared)
                    if (activeCallId != id) return
                    streamIdsByMid = ids
                }
                if (callbacks != null) {
                    acc.links["acknowledgement"]?.let { ackUrl ->
                        val ackLinks = signaling.sendAcceptanceAck(ackUrl, callbacks, activeChainId)
                        if (activeCallId != id) return
                        activeMediaLinks.putAll(ackLinks)
                        ackLinks["callLeg"]?.let { activeCallLegUrl = it }
                    }
                }

                if (activeCallId != id) return
                val connectedAt = System.currentTimeMillis()
                _uiState.value =
                    _uiState.value.copy(
                        phase =
                            CallPhase.Connected(
                                title = activeTitle,
                                connectedAtMs = connectedAt,
                                photoUserId = activePhotoId,
                            ),
                    )
                CallForegroundService.updateOngoing(context, notificationSession, activeTitle, "In call", connectedAt)
                startKeepAlive(acc.keepAliveSeconds ?: 30L)
                startStatsLogging()
                if (announceRejoin) {
                    announceRejoin = false
                    _notices.trySend("You're back in the meeting. Your microphone and camera are off.")
                }

                val conv = activeConversation
                val from = activeLocalParticipant
                if (conv != null && from != null) {
                    runCatching { signaling.updateMuted(conv, from, _uiState.value.isMuted, activeChainId) }
                }
                if (activeCallId != id) return
                syncRemoteVideoSubscriptions()

                if (activeIsEcho && !echoBotAdded) {
                    echoBotAdded = true
                    if (conv != null && from != null && callbacks != null) {
                        val myId = from.mri.removePrefix("8:orgid:")
                        val botId = FlightProxySignaling.ECHO_BOT_MRI.removePrefix("28:")
                        val echoThread = conv.chatThread ?: "19:${myId}_$botId@unq.gbl.spaces"
                        runCatching {
                            signaling.addEchoBot(
                                conversation = conv,
                                from = from,
                                threadId = echoThread,
                                callbacks = callbacks,
                                chainId = activeChainId,
                            )
                        }.onFailure { Log.w(TAG, "addEchoBot failed: ${it.message}") }
                    }
                }
            } catch (e: Exception) {
                if (activeCallId != id) return
                Log.e(TAG, "Failed to apply call acceptance", e)
                _errors.trySend("Media setup failed. Please try again.")
                finishCall("Media error", id)
            }
        }

        private suspend fun handleRenegotiation(reneg: CallCallbackEvent.MediaRenegotiation) {
            reneg.links["callLeg"]?.let { activeCallLegUrl = it }
            val answerUrl = reneg.links["mediaAnswer"] ?: return
            val from = activeLocalParticipant ?: return
            val callbacks = activeCallbacks ?: return
            try {
                val answerSdp = webRtc.acceptRemoteOffer(reneg.sdp)
                signaling.acceptIncoming(
                    acceptanceUrl = answerUrl,
                    from = from,
                    answerSdp = answerSdp,
                    mediaLegId = UUID.randomUUID().toString(),
                    callbacks = callbacks,
                    modalities = listOf("Audio"),
                    chainId = activeChainId,
                )
                if (_uiState.value.phase is CallPhase.InLobby) {
                    val connectedAt = System.currentTimeMillis()
                    _uiState.value =
                        _uiState.value.copy(
                            phase =
                                CallPhase.Connected(
                                    title = activeTitle,
                                    connectedAtMs = connectedAt,
                                    photoUserId = activePhotoId,
                                ),
                        )
                    CallForegroundService.updateOngoing(context, notificationSession, activeTitle, "In call", connectedAt)
                    startStatsLogging()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Renegotiation handling failed: ${e.message}")
            }
        }

        // ─── In-call controls ────────────────────────────────────────

        fun admit(mri: String) {
            val callId = activeCallId ?: return
            val conversation = activeConversation ?: return
            val from = activeLocalParticipant ?: return
            val callbacks = activeCallbacks ?: return
            val person = rosterMap[mri]?.takeIf { it.inLobby } ?: return
            val chainId = activeChainId
            scope.launch {
                try {
                    signaling.admit(conversation, from, person, callbacks, chainId)
                    Log.i(TAG, "Admit sent")
                } catch (e: Exception) {
                    Log.w(TAG, "Admit failed", e)
                    if (activeCallId == callId) _errors.trySend(ADMIT_ERROR)
                }
            }
        }

        fun toggleMute() = setMute(null)

        @Synchronized private fun setMute(system: Boolean?) {
            if (_uiState.value.phase is CallPhase.Ended || _uiState.value.phase is CallPhase.Idle) return
            val next = if (system == null) muteState.toggleLocal() else muteState.setSystem(system)
            if (_uiState.value.isMuted == next) return
            webRtc.setMicMuted(next)
            _uiState.update { it.copy(isMuted = next) }
            val conv = activeConversation
            val from = activeLocalParticipant
            if (conv != null && from != null) {
                scope.launch {
                    runCatching { signaling.updateMuted(conv, from, next, activeChainId) }
                }
            }
        }

        fun toggleCamera() {
            if (_uiState.value.phase !is CallPhase.Connected && _uiState.value.phase !is CallPhase.Outgoing) return
            if (restartJob?.isActive == true) return
            val turningOn = !_uiState.value.isCameraOn
            scope.launch {
                try {
                    if (turningOn) {
                        val started = webRtc.startCamera(frontFacing = _uiState.value.isFrontCamera)
                        if (!started) {
                            _errors.trySend("Could not start camera")
                            return@launch
                        }
                        if (audioRoutes.activeRoute.value == AudioRoute.EARPIECE) {
                            audioRoutes.selectRoute(AudioRoute.SPEAKER)
                        }
                    } else {
                        webRtc.stopCamera()
                    }
                    _uiState.value = _uiState.value.copy(isCameraOn = turningOn)

                    val camMid = activePreparedOffer?.cameraMid ?: "1"
                    val updateDescUrl = activeMediaLinks["updateMediaDescriptions"]
                    val renegUrl = activeMediaLinks["mediaRenegotiation"]
                    val from = activeLocalParticipant
                    val callbacks = activeCallbacks
                    if (updateDescUrl != null) {
                        runCatching {
                            signaling.updateMediaDescriptions(
                                url = updateDescUrl,
                                mid = camMid,
                                sending = turningOn,
                                requestId = ++mediaDescReqId,
                                chainId = activeChainId,
                            )
                        }.onFailure { Log.w(TAG, "updateMediaDescriptions failed: ${it.message}") }
                    } else if (renegUrl != null && from != null && callbacks != null && !activeIsEcho) {
                        runCatching {
                            val offer = webRtc.createLocalOffer(waitForCandidates = activeIsOneToOne, includeVideoLines = true)
                            activePreparedOffer = offer
                            signaling.renegotiateMedia(
                                url = renegUrl,
                                from = from,
                                callbacks = callbacks,
                                offerSdp = offer.teamsSdp,
                                mediaLegId = UUID.randomUUID().toString(),
                                modalities = if (turningOn) listOf("Audio", "Video") else listOf("Audio"),
                                direct = activeIsOneToOne,
                                chainId = activeChainId,
                            )
                        }.onFailure { Log.w(TAG, "renegotiateMedia failed: ${it.message}") }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "toggleCamera failed", e)
                    _errors.trySend("Camera error. Please try again.")
                }
            }
        }

        fun switchCamera() {
            if (!_uiState.value.isCameraOn) return
            webRtc.switchCamera { isFront ->
                _uiState.value = _uiState.value.copy(isFrontCamera = isFront)
            }
        }

        fun selectAudioRoute(route: AudioRoute) = audioRoutes.selectRoute(route)

        fun cycleSpeaker() = audioRoutes.cycleSpeaker()

        fun setMinimized(minimized: Boolean) {
            _uiState.value = _uiState.value.copy(isMinimized = minimized)
        }

        @Synchronized fun hangUp() {
            val phase = _uiState.value.phase
            if (phase is CallPhase.Idle || phase is CallPhase.Ended) return
            if (phase is CallPhase.IncomingRinging) {
                declineIncoming()
                return
            }
            val callLeg = activeCallLegUrl
            val conv = activeConversation
            val from = activeLocalParticipant
            val chainId = activeChainId
            val wasConnecting = phase is CallPhase.Outgoing
            endLocally("Call ended")

            scope.launch {
                if (callLeg != null) {
                    runCatching { signaling.endCallLeg(callLeg, chainId) }
                }
                if (conv != null && from != null) {
                    runCatching { signaling.leaveConversation(conv, from, cancel = wasConnecting, chainId = chainId) }
                }
            }
        }

        fun teardownOnLogout() {
            relayClient.clearCache()
            if (_uiState.value.phase !is CallPhase.Idle) {
                hangUp()
            }
        }

        // ─── Helpers ─────────────────────────────────────────────────

        private suspend fun ensureTrouterSurl(id: String): String? {
            if (activeCallId != id) return null
            api.currentSurl?.let { return it }
            val original = _uiState.value.phase
            if (original is CallPhase.Outgoing) {
                _uiState.update { state ->
                    if (state.phase == original) state.copy(phase = original.copy(status = "Reconnecting to Teams…")) else state
                }
            }
            Log.i(TAG, "Waiting for Trouter registration")
            api.connectForCall()
            val address =
                awaitRegistration(
                    api.registered,
                    { api.currentSurl },
                    uiState.map {
                        activeCallId == id &&
                            it.phase !is CallPhase.Ended
                    },
                )
            if (activeCallId != id) return null
            if (address == null) {
                Log.w(TAG, "Trouter registration timed out before call setup")
                _errors.trySend("Could not connect to Teams. Check your network and try again.")
                finishCall("Connection timed out", id)
                return null
            }
            if (original is CallPhase.Outgoing) {
                _uiState.update { state -> if (state.phase is CallPhase.Outgoing) state.copy(phase = original) else state }
            }
            return address
        }

        private fun startKeepAlive(intervalSeconds: Long) {
            keepAliveJob?.cancel()
            val delayMs = (intervalSeconds.coerceIn(15L, 120L)) * 1000L
            keepAliveJob =
                scope.launch {
                    while (true) {
                        delay(delayMs)
                        val leg = activeCallLegUrl ?: continue
                        runCatching { signaling.keepCallAlive(leg, activeChainId) }
                    }
                }
        }

        private fun onIceStateChanged(state: PeerConnection.IceConnectionState) {
            iceReady = state == PeerConnection.IceConnectionState.CONNECTED || state == PeerConnection.IceConnectionState.COMPLETED
            if (iceReady) health.restored()
            if (state == PeerConnection.IceConnectionState.DISCONNECTED || state == PeerConnection.IceConnectionState.FAILED) {
                if (probe == null && _uiState.value.phase is CallPhase.Connected) {
                    val stats = _uiState.value.callStats
                    probe = RecoveryProbe(stats.audioPackets, stats.decodedByMid, activePreparedOffer?.shareMid)
                }
                health.lost(SystemClock.elapsedRealtime(), state == PeerConnection.IceConnectionState.FAILED)
            }
            _uiState.update { state ->
                val phase = state.phase as? CallPhase.Connected ?: return@update state
                state.copy(recovering = probe != null, phase = phase.copy(iceConnected = iceReady))
            }
        }

        private fun recoverIce(id: String) {
            val url = activeMediaLinks["mediaRenegotiation"]
            val prior = activePreparedOffer
            val from = activeLocalParticipant
            if (url == null || prior == null || from == null || activeIsEcho) {
                _errors.trySend("Connection lost. Rejoin if media does not resume.")
                return
            }
            val previousCallbacks = activeCallbacks
            val chain = activeChainId
            restartJob =
                scope.launch {
                    var pending: CompletableDeferred<Unit>? = null
                    try {
                        val callbacks = CallbackLinks(api.currentSurl ?: return@launch, id)
                        if (activeCallId != id || iceReady) return@launch
                        if (!webRtc.canRestartIce()) {
                            health.deferRestart()
                            return@launch
                        }
                        val offer =
                            webRtc.createLocalOffer(
                                waitForCandidates = true,
                                restart = true,
                                includeVideoLines = prior.cameraMid != null,
                            )
                        if (activeCallId != id) return@launch
                        pending = CompletableDeferred()
                        restartAnswer = pending
                        activePreparedOffer = offer
                        activeCallbacks = callbacks
                        signaling.renegotiateMedia(
                            url,
                            from,
                            callbacks,
                            offer.teamsSdp,
                            UUID.randomUUID().toString(),
                            if (prior.cameraMid != null) listOf("Audio", "Video") else listOf("Audio"),
                            activeIsOneToOne,
                            chain,
                        )
                        check(withTimeoutOrNull(12000) { pending.await() } != null)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (activeCallId == id) {
                            if (activePreparedOffer === prior || pending != null) {
                                runCatching { webRtc.rollbackRestart() }
                                if (activeCallId == id) {
                                    activePreparedOffer = prior
                                    activeCallbacks = previousCallbacks
                                }
                            }
                            Log.w(TAG, "ICE restart unavailable: ${e.javaClass.simpleName}")
                            handleFailedRestart(id)
                        }
                    } finally {
                        if (restartAnswer === pending) restartAnswer = null
                    }
                }
        }

        // The rollback suspends. A hangup or a fast rejoin can replace the call before this runs.
        @Synchronized private fun handleFailedRestart(id: String) {
            if (activeCallId != id || iceReady) return
            // The Trouter socket can look connected for a while after the network is gone.
            val online = api.currentSurl != null && (api.validatedNetwork != null || mediaNetwork == null)
            when (afterFailedRestart(retryMeeting != null, online, allowSlowRetry)) {
                FailedRestart.REJOIN -> rejoinStalledMeeting()
                FailedRestart.RETRY_ONLINE -> health.deferRestart()
                FailedRestart.ASK_USER -> _errors.trySend("Media reconnect failed. Please rejoin the call.")
            }
        }

        fun setAppInBackground(inBackground: Boolean) {
            if (_uiState.value.isCameraOn) {
                webRtc.setCameraPaused(inBackground)
            }
        }

        @Synchronized private fun verifyRecovery(
            id: String,
            stats: CallStats,
        ) {
            val check = probe ?: return
            if (activeCallId != id) return
            // On a new network, do not wait for an ICE restart that Teams may never answer.
            if (!iceReady) {
                // The restart still uses the connection until its offer is ready. Closing it then can crash.
                if (restartJob?.isActive == true && restartAnswer == null) return
                if (api.currentSurl != null &&
                    retryMeeting != null &&
                    check.stalledOnNewNetwork(
                        mediaNetwork,
                        api.validatedNetwork,
                        stats.audioPackets,
                        stats.decodedByMid,
                        subscribedSourcesByMid.keys.toSet(),
                    )
                ) {
                    Log.i(TAG, "Fast rejoin on validated network change")
                    rejoinStalledMeeting()
                }
                return
            }
            if (restartJob?.isActive == true) return
            val result =
                check.sample(
                    SystemClock.elapsedRealtime(),
                    stats.audioPackets,
                    stats.decodedByMid,
                    subscribedSourcesByMid.keys.toSet(),
                )
            Log.i(TAG, "Media recovery: $result audio=${stats.audioPackets} decoded=${stats.decodedByMid.values.sum()}")
            if (result == RecoveryResult.WAIT) return
            probe = null
            _uiState.update { it.copy(recovering = false) }
            if (result == RecoveryResult.RESUMED) mediaNetwork = api.validatedNetwork
            if (result == RecoveryResult.STALLED) {
                if (allowSlowRetry) rejoinStalledMeeting() else _errors.trySend("Incoming media stalled. Please reconnect.")
            }
        }

        private fun rejoinStalledMeeting() {
            val meeting = retryMeeting
            if (meeting == null || api.currentSurl == null) {
                _errors.trySend("Incoming media stalled. Please reconnect.")
                return
            }
            val title = activeTitle
            val leg = activeCallLegUrl
            val chain = activeChainId
            Log.i(TAG, "Rejoining meeting after media stall")
            val conversation = activeConversation
            val participant = activeLocalParticipant
            finishCall("Reconnecting", activeCallId ?: return)
            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                joinTeamsMeeting(meeting, title) {
                    // Teams reuses our endpoint across subscriptions. Finish both old requests first.
                    if (leg != null) {
                        runCatching { signaling.endCallLeg(leg, chain) }
                            .onFailure { Log.w(TAG, "Previous leg cleanup failed: ${it.javaClass.simpleName}") }
                    }
                    if (conversation != null && participant != null) {
                        signaling.leaveConversation(conversation, participant, cancel = false, chainId = chain)
                    }
                }
            }
        }

        private fun startStatsLogging() {
            val id = activeCallId ?: return
            val connected = _uiState.value.phase as? CallPhase.Connected ?: return
            _uiState.value = _uiState.value.copy(phase = connected.copy(iceConnected = iceReady))
            telecom.connected()
            statsJob?.cancel()
            statsJob =
                scope.launch {
                    while (true) {
                        delay(if (probe != null) 1000L else 3000L)
                        if (activeCallId != id) return@launch
                        if (api.currentSurl != null &&
                            !iceReady &&
                            restartJob?.isActive != true &&
                            health.shouldRestart(SystemClock.elapsedRealtime())
                        ) {
                            recoverIce(id)
                        }
                        webRtc.collectStats { stats ->
                            if (activeCallId == id && _uiState.value.phase is CallPhase.Connected) {
                                Log.d(
                                    TAG,
                                    "Audio RTP in=${stats.audioPackets} out=${stats.sentAudioPackets} muted=${_uiState.value.isMuted}",
                                )
                                val pendingProbe = probe

                                val stalled =
                                    health.stalled(
                                        SystemClock.elapsedRealtime(),
                                        subscribedSourcesByMid.toMap(),
                                        stats.decodedByMid,
                                        activePreparedOffer?.shareMid,
                                        stats.packetsByMid,
                                    )
                                if (stalled.isNotEmpty() && iceReady) {
                                    scope.launch refresh@{
                                        if (activeCallId != id) return@refresh
                                        stalled.forEach { subscribedSourcesByMid.remove(it) }
                                        syncRemoteVideoSubscriptions()
                                    }
                                }
                                _uiState.update { if (activeCallId == id) it.copy(callStats = stats) else it }
                                if (pendingProbe != null) {
                                    scope.launch {
                                        if (probe === pendingProbe) verifyRecovery(id, stats)
                                    }
                                }
                            }
                        }
                    }
                }
        }

        private fun updateRoster(body: org.json.JSONObject) {
            rosterMap =
                TrouterCallEventParser.applyRosterUpdate(
                    current = rosterMap,
                    body = body,
                    ownEndpointId = activeLocalParticipant?.endpointId,
                    ownMri = activeLocalParticipant?.mri,
                )
            val canAdmit = activeConversation?.links?.containsKey(FlightProxySignaling.ADMIT_LINK) == true
            _uiState.value = _uiState.value.copy(participants = rosterMap.values.toList(), canAdmit = canAdmit)
            Log.d(
                TAG,
                "Roster: people=${rosterMap.size} waiting=${rosterMap.values.count { it.inLobby }} canAdmit=$canAdmit " +
                    "cameras=${rosterMap.values.count { it.videoSourceId != null }} update=[${TrouterCallEventParser.rosterShape(body)}]",
            )
            syncRemoteVideoSubscriptions()

            // EchoWatch: Echo Bot leaves after playing back the test recording — end call cleanly.
            if (activeIsEcho) {
                if (FlightProxySignaling.ECHO_BOT_MRI in rosterMap) {
                    echoBotSeen = true
                } else if (echoBotSeen) {
                    Log.d(TAG, "Echo Bot left the call — hanging up")
                    hangUp()
                }
            } else if (activeIsOneToOne) {
                val ownMri = activeLocalParticipant?.mri
                val hasOther = rosterMap.keys.any { it != ownMri }
                if (hasOther) {
                    remotePeerSeen = true
                } else if (remotePeerSeen && _uiState.value.phase is CallPhase.Connected) {
                    Log.d(TAG, "Remote peer left 1:1 call — hanging up")
                    hangUp()
                }
            }
        }

        private fun syncRemoteVideoSubscriptions() {
            val applyUrl = activeMediaLinks["applyChannelParameters"] ?: return
            val prepared = activePreparedOffer ?: return
            val participants = rosterMap.values

            // 1. Subscribe to active remote screen share (VBSS)
            val shareMid = prepared.shareMid
            val shareStreamId = shareMid?.let { streamIdsByMid[it] }
            if (shareMid != null && shareStreamId != null) {
                val sharerSource = participants.firstNotNullOfOrNull { it.screenSourceId }
                if (subscribedSourcesByMid[shareMid] != sharerSource) {
                    if (sharerSource != null) {
                        subscribedSourcesByMid[shareMid] = sharerSource
                        if (audioRoutes.activeRoute.value == AudioRoute.EARPIECE) {
                            audioRoutes.selectRoute(AudioRoute.SPEAKER)
                        }
                    } else {
                        subscribedSourcesByMid.remove(shareMid)
                    }
                    val seq = ++videoSeqNum
                    Log.i(TAG, "Subscribing screen share mid=$shareMid streamId=$shareStreamId sourceId=$sharerSource")
                    scope.launch {
                        runCatching {
                            signaling.subscribeVideoSource(
                                url = applyUrl,
                                mid = shareMid,
                                streamMsid = shareStreamId,
                                sourceId = sharerSource,
                                isScreenShare = true,
                                sequenceNumber = seq,
                                chainId = activeChainId,
                            )
                        }.onFailure { Log.w(TAG, "subscribeVideoSource(share) failed: ${it.message}") }
                    }
                }
            }

            // 2. Subscribe to remote participants' cameras on our receiveMids
            val remoteVideoSources = participants.mapNotNull { it.videoSourceId }.take(prepared.receiveMids.size)
            prepared.receiveMids.forEachIndexed { idx, mid ->
                val streamId = streamIdsByMid[mid] ?: return@forEachIndexed
                val wantedSource = remoteVideoSources.getOrNull(idx)
                if (subscribedSourcesByMid[mid] != wantedSource) {
                    if (wantedSource != null) {
                        subscribedSourcesByMid[mid] = wantedSource
                    } else {
                        subscribedSourcesByMid.remove(mid)
                    }
                    val seq = ++videoSeqNum
                    Log.i(TAG, "Subscribing remote video mid=$mid streamId=$streamId sourceId=$wantedSource")
                    scope.launch {
                        runCatching {
                            signaling.subscribeVideoSource(
                                url = applyUrl,
                                mid = mid,
                                streamMsid = streamId,
                                sourceId = wantedSource,
                                isScreenShare = false,
                                sequenceNumber = seq,
                                chainId = activeChainId,
                            )
                        }.onFailure { Log.w(TAG, "subscribeVideoSource(video) failed: ${it.message}") }
                    }
                }
            }
            _uiState.value = _uiState.value.copy(subscribedRemoteMids = subscribedSourcesByMid.keys.toSet())
        }

        // Stop local capture independently of network latency. Serialize competing hangups.
        private fun endLocally(reason: String) {
            _uiState.update { it.copy(phase = CallPhase.Ended(activeTitle, reason)) }
            activeCallId = null
            webRtc.setMicMuted(true)
            scope.launch { finishCall(reason, null) }
        }

        @Synchronized private fun finishCall(
            reason: String,
            expectedId: String?,
        ) {
            // Check ownership under the same lock as teardown. A local hangup already cleared the id.
            if (activeCallId != expectedId) return
            if (activeCallId == null && _uiState.value.phase is CallPhase.Ended && clearEndedJob?.isActive == true) return
            meetingJoinId = null
            joinDeadline?.cancel()
            joinDeadline = null
            mediaNetwork = null
            retryMeeting = null
            announceRejoin = false
            probe = null
            muteState.reset()
            keepAliveJob?.cancel()
            keepAliveJob = null
            statsJob?.cancel()
            statsJob = null
            restartJob?.cancel()
            restartAnswer = null
            activeCallId = null
            telecom.finish(reason == "Declined")
            webRtc.closeSession()
            audioRoutes.stop()
            notifications.dismissIncoming()
            CallForegroundService.stop(context)

            val title = activeTitle.ifBlank { "Call" }
            health = MediaHealth()
            iceReady = false
            activeConversation = null
            activePreparedOffer = null
            activeCallLegUrl = null
            activeIncoming = null
            activeIncomingOfferSdp = null
            activeIncomingLinks = emptyMap()
            activeLocalParticipant = null
            activeCallbacks = null
            activeMediaLinks.clear()
            streamIdsByMid = emptyMap()
            subscribedSourcesByMid.clear()
            rosterMap = emptyMap()

            _uiState.value =
                CallUiState(
                    phase = CallPhase.Ended(title = title, reason = reason),
                    isMinimized = false,
                )
            clearEndedJob?.cancel()
            clearEndedJob =
                scope.launch {
                    delay(1_800)
                    if (_uiState.value.phase is CallPhase.Ended) {
                        _uiState.value = CallUiState()
                    }
                }
        }

        private suspend fun runDemoCall(
            title: String,
            photoUserId: String? = null,
        ) {
            activeTitle = title
            activePhotoId = photoUserId
            _uiState.value = CallUiState(phase = CallPhase.Outgoing(title, "Calling (demo)…", photoUserId))
            delay(1_200)
            if (_uiState.value.phase !is CallPhase.Outgoing) return
            _uiState.value =
                _uiState.value.copy(
                    phase = CallPhase.Connected(title, System.currentTimeMillis(), photoUserId, iceConnected = true),
                    participants =
                        listOf(
                            CallParticipant("8:orgid:you", "You", isMuted = false),
                            CallParticipant("8:orgid:peer", title, isMuted = false),
                        ),
                )
        }

        private companion object {
            const val TAG = "CallEngine"
            const val ADMIT_ERROR = "Couldn't let this person in. Please try again."
        }
    }

internal fun isMeetingHandoff(
    codes: Map<String, Int>,
    meeting: Boolean,
    outgoing: Boolean,
): Boolean = meeting && outgoing && codes["code"] == 409 && codes["subCode"] == 5704
