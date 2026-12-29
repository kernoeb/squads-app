package com.squads.app.calling.media

import android.content.Context
import android.util.Log
import com.squads.app.calling.signaling.NgcSdpTranslator
import com.squads.app.calling.signaling.RelayGrant
import com.squads.app.calling.signaling.RemoteOffer
import com.squads.app.calling.signaling.SignaledOffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

data class PreparedOffer(
    val browserOfferSdp: String,
    val signaledOffer: SignaledOffer,
    val teamsSdp: String,
    val cameraMid: String? = null,
    val receiveMids: List<String> = emptyList(),
    val shareMid: String? = null,
)

data class RemoteVideoStream(
    val mid: String,
    val track: VideoTrack,
    val isScreenShare: Boolean,
)

enum class CallQuality {
    UNKNOWN,
    GOOD,
    FAIR,
    POOR,
}

data class CallStats(
    val sentAudioPackets: Long = 0,
    val audioPackets: Long = 0,
    val packetsByMid: Map<String, Long> = emptyMap(),
    val decodedByMid: Map<String, Long> = emptyMap(),
    val quality: CallQuality = CallQuality.UNKNOWN,
    val rttMs: Int? = null,
    val packetLossPct: Int? = null,
    val videoCodec: String? = null,
    val avcDecoders: String? = null,
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    val videoFps: Int? = null,
)

@Singleton
class WebRtcCallManager
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        // Using a disposed native object crashes the app, so every use of the session holds this lock.
        private val sessionLock = Mutex()
        private val closes = AtomicInteger()

        @Volatile private var closesAtOpen = 0

        private val trackLock = Any()

        @Volatile private var pauseWanted = false

        private val initialized = AtomicBoolean(false)
        private var eglBase: EglBase? = null
        private var avcFactory: AvcDecoderFactory? = null
        private var factory: PeerConnectionFactory? = null

        private var peerConnection: PeerConnection? = null
        private var audioSource: AudioSource? = null
        private var localAudioTrack: AudioTrack? = null

        // Video capture & transceivers (never cache RtpTransceiver/RtpSender across pc.transceivers calls)
        private var cameraSenderId: String? = null
        private var cameraMid: String? = null
        private var shareMid: String? = null
        private var receiveMids: List<String> = emptyList()

        @Volatile private var videoSource: VideoSource? = null
        private var adaptiveVideo = AdaptiveVideo()

        @Synchronized private fun releaseVideoSource() {
            val source = videoSource
            videoSource = null
            adaptiveVideo = AdaptiveVideo()
            runCatching { source?.dispose() }
        }

        @Synchronized private fun adaptVideo(
            source: VideoSource?,
            quality: CallQuality,
        ) {
            if (source == null || source !== videoSource || cameraPaused) return
            val profile = adaptiveVideo.sample(quality) ?: return
            source.adaptOutputFormat(profile.width, profile.height, profile.fps)
            Log.d(TAG, "Camera output profile: $profile")
        }

        private var localVideoTrack: VideoTrack? = null
        private var cameraCapturer: CameraVideoCapturer? = null
        private var surfaceTextureHelper: SurfaceTextureHelper? = null
        private var isFrontCamera = true
        private var cameraPaused = false
        private var prevInboundPackets = 0L
        private var prevInboundLost = 0L

        private val gatheredCandidates = CopyOnWriteArrayList<String>()
        private var iceGatheringDone = CompletableDeferred<Unit>()
        private var relayCandidateFound = CompletableDeferred<Unit>()

        private val _localVideo = MutableStateFlow<VideoTrack?>(null)
        val localVideo: StateFlow<VideoTrack?> = _localVideo

        private val _remoteVideos = MutableStateFlow<List<RemoteVideoStream>>(emptyList())
        val remoteVideos: StateFlow<List<RemoteVideoStream>> = _remoteVideos

        // WebRTC may wrap the same native EGL context in a new object on every read.
        // Keep one identity for the lifetime of the shared factory and its renderers.
        val sharedEglContext: EglBase.Context by lazy {
            ensureFactory()
            requireNotNull(eglBase).eglBaseContext
        }

        @Synchronized
        private fun ensureFactory(): PeerConnectionFactory {
            factory?.let { return it }
            if (initialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions
                        .builder(context)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions(),
                )
            }
            val egl = EglBase.create()
            eglBase = egl
            val adm =
                JavaAudioDeviceModule
                    .builder(context)
                    .setUseHardwareAcousticEchoCanceler(true)
                    .setUseHardwareNoiseSuppressor(true)
                    .createAudioDeviceModule()
            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)
            val decoderFactory = AvcDecoderFactory(egl.eglBaseContext).also { avcFactory = it }
            val created =
                PeerConnectionFactory
                    .builder()
                    .setAudioDeviceModule(adm)
                    .setVideoEncoderFactory(encoderFactory)
                    .setVideoDecoderFactory(decoderFactory)
                    .createPeerConnectionFactory()
            adm.release()
            factory = created
            return created
        }

        suspend fun openSession(
            relayGrant: RelayGrant,
            includeVideoLines: Boolean,
            muted: () -> Boolean,
            isActive: () -> Boolean,
            onIceStateChange: (PeerConnection.IceConnectionState) -> Unit,
        ) = withSession {
            // Read before isActive: a hangup clears the call first and closes the session after.
            closesAtOpen = closes.get()
            releaseSession()
            if (!isActive()) throw CancellationException("The call ended before its session opened")
            val pcf = ensureFactory()
            gatheredCandidates.clear()
            iceGatheringDone = CompletableDeferred()
            relayCandidateFound = CompletableDeferred()

            val config =
                PeerConnection.RTCConfiguration(relayGrant.toIceServers()).apply {
                    sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
                    rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
                    continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
                }

            val observer =
                object : PeerConnection.Observer {
                    override fun onIceCandidate(candidate: IceCandidate?) {
                        val sdp = candidate?.sdp ?: return
                        gatheredCandidates += sdp
                        val lower = sdp.lowercase()
                        if (" udp " in lower && " typ relay" in lower) {
                            relayCandidateFound.complete(Unit)
                        }
                    }

                    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                        if (state == PeerConnection.IceGatheringState.COMPLETE) {
                            iceGatheringDone.complete(Unit)
                        }
                    }

                    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                        Log.d(TAG, "ICE state: $state")
                        if (state != null) onIceStateChange(state)
                    }

                    override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit

                    override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

                    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit

                    override fun onAddStream(stream: MediaStream?) = Unit

                    override fun onRemoveStream(stream: MediaStream?) = Unit

                    override fun onDataChannel(channel: DataChannel?) = Unit

                    override fun onRenegotiationNeeded() = Unit

                    override fun onAddTrack(
                        receiver: RtpReceiver?,
                        mediaStreams: Array<out MediaStream>?,
                    ) {
                        Log.d(TAG, "Remote track added: ${receiver?.track()?.kind()}")
                    }

                    override fun onTrack(transceiver: RtpTransceiver?) {
                        val track = transceiver?.receiver?.track() ?: return
                        val mid = transceiver.mid ?: return
                        Log.d(TAG, "Remote transceiver track: kind=${track.kind()} mid=$mid")
                        if (track is VideoTrack) {
                            val isShare = (mid == shareMid)
                            val updated =
                                _remoteVideos.value.filterNot { it.mid == mid } +
                                    RemoteVideoStream(mid = mid, track = track, isScreenShare = isShare)
                            _remoteVideos.value = updated
                        }
                    }
                }

            val pc =
                pcf.createPeerConnection(config, observer)
                    ?: throw IllegalStateException("Failed to create WebRTC PeerConnection")
            peerConnection = pc

            // Mid 0: Main Audio
            val audioConstraints =
                MediaConstraints().apply {
                    mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                    mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
                }
            val src = pcf.createAudioSource(audioConstraints)
            val track = pcf.createAudioTrack("squads-audio-0", src)
            audioSource = src
            synchronized(trackLock) {
                track.setEnabled(!muted())
                localAudioTrack = track
            }
            pc.addTrack(track, listOf("squads-stream"))

            if (includeVideoLines) {
                // Mid 1: Camera (sendrecv)
                val camTx =
                    pc.addTransceiver(
                        MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                        RtpTransceiver.RtpTransceiverInit(
                            RtpTransceiver.RtpTransceiverDirection.SEND_RECV,
                            listOf("camera"),
                        ),
                    )
                cameraSenderId = runCatching { camTx?.sender?.id() }.getOrNull()
                // Mids 2..5: Remote video receive slots (recvonly)
                repeat(REMOTE_VIDEO_SLOTS) {
                    pc.addTransceiver(
                        MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                        RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
                    )
                }
                // Mid 6: Remote screen share (VBSS applicationsharing-video, recvonly)
                pc.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
                )
            }
        }

        private suspend fun <T> withSession(block: suspend () -> T): T =
            withContext(Dispatchers.Default) { sessionLock.withLock { block() } }

        private fun isClosing() = closes.get() != closesAtOpen

        suspend fun canRestartIce() = withSession { peerConnection?.signalingState() == PeerConnection.SignalingState.STABLE }

        suspend fun rollbackOffer() = withSession { peerConnection?.rollbackPendingOffer() }

        private suspend fun PeerConnection.rollbackPendingOffer() {
            if (signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
                awaitSetLocalDescription(SessionDescription(SessionDescription.Type.ROLLBACK, ""))
            }
        }

        suspend fun createLocalOffer(
            waitForCandidates: Boolean,
            restart: Boolean = false,
            includeVideoLines: Boolean = false,
        ): PreparedOffer =
            withSession {
                val pc = peerConnection ?: throw IllegalStateException("PeerConnection not open")
                if (restart) {
                    check(pc.signalingState() == PeerConnection.SignalingState.STABLE)
                    gatheredCandidates.clear()
                    iceGatheringDone = CompletableDeferred()
                    relayCandidateFound = CompletableDeferred()
                    pc.restartIce()
                }
                val constraints =
                    MediaConstraints().apply {
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", includeVideoLines.toString()))
                    }
                val rawOffer = pc.awaitCreateOffer(constraints)
                val normalizedSdp = NgcSdpTranslator.withTeamsRedPayload(rawOffer.description)
                pc.awaitSetLocalDescription(SessionDescription(SessionDescription.Type.OFFER, normalizedSdp))

                // Identify video mids assigned by Unified Plan
                val videoMids =
                    pc.transceivers
                        .filter { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }
                        .mapNotNull { it.mid }
                val camMid = if (includeVideoLines) videoMids.firstOrNull() else null
                val shMid = if (includeVideoLines && videoMids.size >= 2) videoMids.last() else null
                val rxMids =
                    if (includeVideoLines && videoMids.size > 2) {
                        videoMids.subList(1, videoMids.size - 1)
                    } else {
                        emptyList()
                    }
                cameraMid = camMid
                shareMid = shMid
                receiveMids = rxMids

                if (waitForCandidates) {
                    waitForRelayOrGathering()
                    if (restart) check(gatheredCandidates.isNotEmpty())
                }
                val screenSet = setOfNotNull(shMid)
                val signaled = NgcSdpTranslator.toTeamsOffer(normalizedSdp, screenShareMids = screenSet)
                val finalTeamsSdp =
                    if (gatheredCandidates.isNotEmpty()) {
                        NgcSdpTranslator.withCandidates(signaled.sdp, gatheredCandidates.toList(), isOffer = true)
                    } else {
                        signaled.sdp
                    }
                PreparedOffer(
                    browserOfferSdp = normalizedSdp,
                    signaledOffer = signaled,
                    teamsSdp = finalTeamsSdp,
                    cameraMid = camMid,
                    receiveMids = rxMids,
                    shareMid = shMid,
                )
            }

        suspend fun applyRemoteAnswer(
            teamsAnswerSdp: String,
            preparedOffer: PreparedOffer,
        ): Map<String, Long> =
            withSession {
                val pc = peerConnection ?: throw IllegalStateException("PeerConnection not open")
                val browserAnswer =
                    NgcSdpTranslator.toBrowserAnswer(
                        teamsSdp = teamsAnswerSdp,
                        offer = preparedOffer.signaledOffer,
                        browserOfferSdp = preparedOffer.browserOfferSdp,
                    )
                val directions = NgcSdpTranslator.parse(browserAnswer).media.map { "${it.kind}:${it.direction() ?: "sendrecv"}" }
                Log.i(TAG, "Answer directions: $directions")
                pc.awaitSetRemoteDescription(SessionDescription(SessionDescription.Type.ANSWER, browserAnswer))
                NgcSdpTranslator.extractStreamIds(teamsAnswerSdp, preparedOffer.signaledOffer)
            }

        suspend fun acceptRemoteOffer(
            teamsOfferSdp: String,
            withdrawOwnOffer: Boolean = false,
        ): String =
            withSession {
                val pc = peerConnection ?: throw IllegalStateException("PeerConnection not open")
                if (withdrawOwnOffer) pc.rollbackPendingOffer()
                val remote: RemoteOffer = NgcSdpTranslator.fromTeamsOffer(teamsOfferSdp)
                val remoteShareMid =
                    remote.lines
                        .firstOrNull { it.role == com.squads.app.calling.signaling.LineRole.SCREEN_SHARE }
                        ?.browserMids
                        ?.lastOrNull()
                if (remoteShareMid != null) shareMid = remoteShareMid

                pc.awaitSetRemoteDescription(SessionDescription(SessionDescription.Type.OFFER, remote.browserSdp))

                // Record camera sender ID if remote offered video
                if (cameraSenderId == null) {
                    cameraSenderId =
                        pc.transceivers
                            .firstOrNull {
                                it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO && it.mid != shareMid
                            }?.let { tx -> runCatching { tx.sender?.id() }.getOrNull() }
                }

                val constraints =
                    MediaConstraints().apply {
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
                    }
                val rawAnswer = pc.awaitCreateAnswer(constraints)
                val normalizedAnswer = NgcSdpTranslator.withTeamsRedPayload(rawAnswer.description)
                pc.awaitSetLocalDescription(SessionDescription(SessionDescription.Type.ANSWER, normalizedAnswer))

                waitForRelayOrGathering()
                val signaled = NgcSdpTranslator.toTeamsAnswer(normalizedAnswer, remote)
                if (gatheredCandidates.isNotEmpty()) {
                    NgcSdpTranslator.withCandidates(signaled.sdp, gatheredCandidates.toList(), isOffer = false)
                } else {
                    signaled.sdp
                }
            }

        // ─── Camera2 control ─────────────────────────────────────────

        private fun findCameraSender(pc: PeerConnection?): RtpSender? {
            if (pc == null) return null
            val senders =
                try {
                    pc.senders
                } catch (e: Exception) {
                    Log.w(TAG, "pc.senders failed: ${e.message}")
                    return null
                }
            return senders.firstOrNull { s ->
                cameraSenderId != null && runCatching { s.id() }.getOrNull() == cameraSenderId
            } ?: senders.firstOrNull { s ->
                runCatching { s.streams.contains("camera") || s.track() is VideoTrack }.getOrDefault(false)
            }
        }

        suspend fun startCamera(
            frontFacing: Boolean = true,
            isActive: () -> Boolean,
        ): Boolean =
            withSession {
                if (!isActive() || peerConnection == null) return@withSession false
                val pcf = factory ?: return@withSession false
                val egl = eglBase ?: return@withSession false
                if (localVideoTrack != null) return@withSession true

                var capturer: CameraVideoCapturer? = null
                var helper: SurfaceTextureHelper? = null
                var vSource: VideoSource? = null
                var vTrack: VideoTrack? = null
                try {
                    val enumerator = Camera2Enumerator(context)
                    val deviceNames = enumerator.deviceNames
                    val targetName =
                        deviceNames.firstOrNull { name ->
                            if (frontFacing) enumerator.isFrontFacing(name) else enumerator.isBackFacing(name)
                        } ?: deviceNames.firstOrNull()
                            ?: return@withSession false

                    capturer = enumerator.createCapturer(targetName, null) ?: return@withSession false
                    helper = SurfaceTextureHelper.create("SquadsCamera", egl.eglBaseContext)
                    vSource = pcf.createVideoSource(capturer.isScreencast)
                    capturer.initialize(helper, context, vSource.capturerObserver)
                    capturer.startCapture(CAMERA_WIDTH, CAMERA_HEIGHT, CAMERA_FPS)

                    vTrack = pcf.createVideoTrack("squads-video-0", vSource).apply { setEnabled(true) }
                    cameraCapturer = capturer
                    surfaceTextureHelper = helper
                    localVideoTrack = vTrack
                    isFrontCamera = enumerator.isFrontFacing(targetName)
                    _localVideo.value = vTrack

                    val pc = peerConnection
                    // WebRTC starts near 300 kbit/s, which keeps the picture small for many seconds.
                    if (pc?.setBitrate(null, CAMERA_START_BITRATE_BPS, null) == false) Log.w(TAG, "setBitrate refused")
                    val sender = findCameraSender(pc)
                    val attached =
                        if (sender != null) {
                            runCatching { sender.setTrack(vTrack, false) }
                                .onFailure { Log.w(TAG, "sender.setTrack failed, falling back to addTrack: ${it.message}") }
                                .getOrDefault(false)
                        } else {
                            false
                        }
                    if (!attached && pc != null) {
                        val added =
                            runCatching { pc.addTrack(vTrack, listOf("camera")) }
                                .onFailure { Log.w(TAG, "pc.addTrack(video) failed: ${it.message}") }
                                .getOrNull()
                        if (added != null) {
                            cameraSenderId = runCatching { added.id() }.getOrNull()
                            configureCameraSenderParameters(added)
                        }
                    } else if (sender != null) {
                        configureCameraSenderParameters(sender)
                    }
                    cameraPaused = false
                    videoSource = vSource
                    applyCameraPause()
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "startCamera failed", e)
                    _localVideo.value = null
                    runCatching { capturer?.stopCapture() }
                    runCatching { capturer?.dispose() }
                    runCatching { vTrack?.dispose() }
                    runCatching { vSource?.dispose() }
                    runCatching { helper?.dispose() }
                    cameraCapturer = null
                    localVideoTrack = null
                    surfaceTextureHelper = null
                    false
                }
            }

        suspend fun stopCamera() =
            withSession {
                val sender = findCameraSender(peerConnection)
                if (sender != null) {
                    runCatching { sender.setTrack(null, false) }
                        .onFailure { Log.w(TAG, "stopCamera setTrack(null) failed: ${it.message}") }
                }
                _localVideo.value = null
                try {
                    cameraCapturer?.stopCapture()
                } catch (_: Exception) {
                }
                try {
                    cameraCapturer?.dispose()
                } catch (_: Exception) {
                }
                cameraCapturer = null
                try {
                    localVideoTrack?.dispose()
                } catch (_: Exception) {
                }
                localVideoTrack = null
                releaseVideoSource()
                try {
                    surfaceTextureHelper?.dispose()
                } catch (_: Exception) {
                }
                surfaceTextureHelper = null
            }

        fun switchCamera(onSwitched: (isFront: Boolean) -> Unit) {
            scope.launch { sessionLock.withLock { cameraCapturer?.let { switchCamera(it, onSwitched) } } }
        }

        private fun switchCamera(
            capturer: CameraVideoCapturer,
            onSwitched: (isFront: Boolean) -> Unit,
        ) {
            capturer.switchCamera(
                object : CameraVideoCapturer.CameraSwitchHandler {
                    override fun onCameraSwitchDone(isFrontCameraNow: Boolean) {
                        isFrontCamera = isFrontCameraNow
                        onSwitched(isFrontCameraNow)
                    }

                    override fun onCameraSwitchError(error: String?) {
                        Log.w(TAG, "Camera switch failed: $error")
                    }
                },
            )
        }

        fun setCameraPaused(paused: Boolean) {
            pauseWanted = paused
            scope.launch { sessionLock.withLock { applyCameraPause() } }
        }

        private fun applyCameraPause() {
            val capturer = cameraCapturer ?: return
            val paused = pauseWanted
            if (cameraPaused == paused) return
            cameraPaused = paused
            localVideoTrack?.setEnabled(!paused)
            if (paused) {
                runCatching { capturer.stopCapture() }
                    .onFailure { Log.w(TAG, "Pause camera capture failed: ${it.message}") }
            } else {
                runCatching { capturer.startCapture(CAMERA_WIDTH, CAMERA_HEIGHT, CAMERA_FPS) }
                    .onFailure { Log.w(TAG, "Resume camera capture failed: ${it.message}") }
            }
        }

        private fun configureCameraSenderParameters(sender: RtpSender) {
            runCatching {
                val params = sender.parameters ?: return
                params.degradationPreference = RtpParameters.DegradationPreference.BALANCED
                params.encodings?.forEach { encoding ->
                    encoding.maxBitrateBps = CAMERA_MAX_BITRATE_BPS
                    encoding.minBitrateBps = CAMERA_MIN_BITRATE_BPS
                    encoding.maxFramerate = CAMERA_FPS
                }
                sender.parameters = params
            }.onFailure { Log.w(TAG, "configureCameraSenderParameters failed: ${it.message}") }
        }

        fun setMicMuted(muted: Boolean) {
            synchronized(trackLock) { localAudioTrack?.setEnabled(!muted) }
        }

        fun collectStats(onStats: (CallStats) -> Unit) {
            // A running offer can hold the lock for a few seconds. The next sample comes soon enough.
            if (!sessionLock.tryLock()) return
            try {
                peerConnection?.let { readStats(it, onStats) }
            } finally {
                sessionLock.unlock()
            }
        }

        private fun readStats(
            pc: PeerConnection,
            onStats: (CallStats) -> Unit,
        ) {
            val sourceAtRequest = videoSource
            pc.getStats { report ->
                val stats = report.statsMap.values
                val selectedId = stats.firstNotNullOfOrNull { it.members["selectedCandidatePairId"] as? String }
                val activePair =
                    selectedId?.let { report.statsMap[it] } ?: stats.firstOrNull {
                        it.type == "candidate-pair" &&
                            (it.members["nominated"] == true || it.members["state"] == "succeeded") &&
                            it.members["currentRoundTripTime"] != null
                    }
                val rttMs =
                    (activePair?.members?.get("currentRoundTripTime") as? Number)
                        ?.toDouble()
                        ?.times(1000.0)
                        ?.toInt()

                val packets = mutableMapOf<String, Long>()
                val decoded = mutableMapOf<String, Long>()
                var sentAudioPackets = 0L
                var audioPackets = 0L
                var totalReceived = 0L
                var totalLost = 0L
                var videoWidth: Int? = null
                var videoHeight: Int? = null
                var videoFps: Int? = null
                var videoCodecId: String? = null

                for (s in stats) {
                    val kind = s.members["kind"]?.toString() ?: s.members["mediaType"]?.toString()
                    if (s.type == "outbound-rtp" && kind == "audio") {
                        sentAudioPackets += (s.members["packetsSent"] as? Number)?.toLong() ?: 0L
                    }
                    if (s.type != "inbound-rtp") continue
                    val recv = (s.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                    val lost = (s.members["packetsLost"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                    if (kind == "audio") audioPackets += recv
                    totalReceived += recv
                    totalLost += lost
                    if (kind == "video") {
                        val mid = s.members["mid"] as? String
                        if (mid != null) packets[mid] = (packets[mid] ?: 0L) + recv
                        val frames = s.members["framesDecoded"] as? Number
                        if (mid != null && frames != null) decoded[mid] = (decoded[mid] ?: 0L) + frames.toLong()
                        val w = (s.members["frameWidth"] as? Number)?.toInt() ?: 0
                        val h = (s.members["frameHeight"] as? Number)?.toInt() ?: 0
                        if (w > 0 && h > 0 && (videoWidth == null || w * h > videoWidth * (videoHeight ?: 0))) {
                            videoWidth = w
                            videoHeight = h
                            videoFps = (s.members["framesPerSecond"] as? Number)?.toInt()
                            videoCodecId = s.members["codecId"]?.toString()
                        }
                    }
                }

                val deltaRecv = (totalReceived - prevInboundPackets).coerceAtLeast(0L)
                val deltaLost = (totalLost - prevInboundLost).coerceAtLeast(0L)
                prevInboundPackets = totalReceived
                prevInboundLost = totalLost
                val lossPct =
                    if (deltaRecv + deltaLost > 0L) {
                        ((deltaLost * 100L) / (deltaRecv + deltaLost)).toInt()
                    } else {
                        0
                    }

                val codecName =
                    videoCodecId
                        ?.let {
                            report.statsMap[it]
                                ?.members
                                ?.get("mimeType")
                                ?.toString()
                        }?.substringAfter('/')
                        ?.uppercase()

                val quality =
                    when {
                        rttMs == null && deltaRecv == 0L -> CallQuality.UNKNOWN
                        (rttMs != null && rttMs > 300) || lossPct >= 8 -> CallQuality.POOR
                        (rttMs != null && rttMs > 150) || lossPct >= 3 -> CallQuality.FAIR
                        else -> CallQuality.GOOD
                    }

                report.statsMap.values.filter { it.members["kind"] == "video" }.forEach { s ->
                    val m = s.members
                    if (s.type == "outbound-rtp" && m["framesEncoded"] != null) {
                        Log.d(
                            TAG,
                            "Video out: ${m["frameWidth"]}x${m["frameHeight"]} fps=${m["framesPerSecond"]} target=${m["targetBitrate"]} " +
                                "limit=${m["qualityLimitationReason"]} encoded=${m["framesEncoded"]} pli=${m["pliCount"]}",
                        )
                    } else if (s.type == "inbound-rtp" && m["framesDecoded"] != null) {
                        Log.d(
                            TAG,
                            "Video in: ${m["frameWidth"]}x${m["frameHeight"]} fps=${m["framesPerSecond"]} " +
                                "freezes=${m["freezeCount"]} frozenSec=${m["totalFreezesDuration"]} lost=${m["packetsLost"]} " +
                                "dropped=${m["framesDropped"]} keys=${m["keyFramesDecoded"]} jitter=${m["jitter"]} " +
                                "bufferSec=${m["jitterBufferDelay"]}/${m["jitterBufferEmittedCount"]} pli=${m["pliCount"]}",
                        )
                    }
                }

                val outgoingBps = (activePair?.members?.get("availableOutgoingBitrate") as? Number)?.toLong()
                adaptVideo(sourceAtRequest, cameraQuality(quality, outgoingBps))
                onStats(
                    CallStats(
                        sentAudioPackets = sentAudioPackets,
                        audioPackets = audioPackets,
                        decodedByMid = decoded,
                        packetsByMid = packets,
                        quality = quality,
                        rttMs = rttMs,
                        packetLossPct = lossPct,
                        videoCodec = codecName,
                        avcDecoders = avcFactory?.activeModes,
                        videoWidth = videoWidth,
                        videoHeight = videoHeight,
                        videoFps = videoFps,
                    ),
                )
            }
        }

        /** Mutes at once. The rest closes as soon as no other operation uses the session. */
        fun closeSession() {
            val close = closes.incrementAndGet()
            setMicMuted(true)
            _localVideo.value = null
            _remoteVideos.value = emptyList()
            scope.launch {
                sessionLock.withLock {
                    // A newer session has already replaced the one to close.
                    if (closesAtOpen < close) releaseSession()
                }
            }
        }

        private fun releaseSession() {
            _localVideo.value = null
            _remoteVideos.value = emptyList()
            try {
                cameraCapturer?.stopCapture()
            } catch (_: Exception) {
            }
            try {
                cameraCapturer?.dispose()
            } catch (_: Exception) {
            }
            cameraCapturer = null
            try {
                localVideoTrack?.dispose()
            } catch (_: Exception) {
            }
            localVideoTrack = null
            releaseVideoSource()
            try {
                surfaceTextureHelper?.dispose()
            } catch (_: Exception) {
            }
            surfaceTextureHelper = null
            cameraSenderId = null
            cameraMid = null
            shareMid = null
            receiveMids = emptyList()
            cameraPaused = false
            prevInboundPackets = 0L
            prevInboundLost = 0L

            try {
                peerConnection?.close()
                peerConnection?.dispose()
            } catch (_: Exception) {
            }
            peerConnection = null
            synchronized(trackLock) {
                runCatching { localAudioTrack?.dispose() }
                localAudioTrack = null
            }
            try {
                audioSource?.dispose()
            } catch (_: Exception) {
            }
            audioSource = null
            gatheredCandidates.clear()
        }

        private suspend fun waitForRelayOrGathering() {
            withTimeoutOrNull(ICE_GATHER_TIMEOUT_MS) {
                val start = System.currentTimeMillis()
                while (!isClosing() && !iceGatheringDone.isCompleted && !relayCandidateFound.isCompleted) {
                    if (System.currentTimeMillis() - start >= ICE_GATHER_TIMEOUT_MS) break
                    delay(50)
                }
                if (!iceGatheringDone.isCompleted) delay(250)
            }
        }

        private companion object {
            const val TAG = "WebRtcCall"
            const val ICE_GATHER_TIMEOUT_MS = 2_500L
            const val REMOTE_VIDEO_SLOTS = 4

            const val CAMERA_WIDTH = 1280
            const val CAMERA_HEIGHT = 720
            const val CAMERA_FPS = 30
            const val CAMERA_MAX_BITRATE_BPS = 2_500_000
            const val CAMERA_START_BITRATE_BPS = 1_000_000
            const val CAMERA_MIN_BITRATE_BPS = 150_000
        }
    }

private suspend fun PeerConnection.awaitCreateOffer(constraints: MediaConstraints): SessionDescription {
    val deferred = CompletableDeferred<SessionDescription>()
    createOffer(
        object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) {
                    deferred.complete(sdp)
                } else {
                    deferred.completeExceptionally(IllegalStateException("Null offer SDP"))
                }
            }

            override fun onCreateFailure(error: String?) {
                deferred.completeExceptionally(IllegalStateException("createOffer failed: $error"))
            }
        },
        constraints,
    )
    return deferred.await()
}

private suspend fun PeerConnection.awaitCreateAnswer(constraints: MediaConstraints): SessionDescription {
    val deferred = CompletableDeferred<SessionDescription>()
    createAnswer(
        object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp != null) {
                    deferred.complete(sdp)
                } else {
                    deferred.completeExceptionally(IllegalStateException("Null answer SDP"))
                }
            }

            override fun onCreateFailure(error: String?) {
                deferred.completeExceptionally(IllegalStateException("createAnswer failed: $error"))
            }
        },
        constraints,
    )
    return deferred.await()
}

private suspend fun PeerConnection.awaitSetLocalDescription(sdp: SessionDescription) {
    val deferred = CompletableDeferred<Unit>()
    setLocalDescription(
        object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                deferred.complete(Unit)
            }

            override fun onSetFailure(error: String?) {
                deferred.completeExceptionally(IllegalStateException("setLocalDescription failed: $error"))
            }
        },
        sdp,
    )
    deferred.await()
}

private suspend fun PeerConnection.awaitSetRemoteDescription(sdp: SessionDescription) {
    val deferred = CompletableDeferred<Unit>()
    setRemoteDescription(
        object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                deferred.complete(Unit)
            }

            override fun onSetFailure(error: String?) {
                deferred.completeExceptionally(IllegalStateException("setRemoteDescription failed: $error"))
            }
        },
        sdp,
    )
    deferred.await()
}

private open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription?) = Unit

    override fun onSetSuccess() = Unit

    override fun onCreateFailure(error: String?) = Unit

    override fun onSetFailure(error: String?) = Unit
}
