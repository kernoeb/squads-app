package com.squads.app.ui.calling

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.squads.app.calling.CallPhase
import com.squads.app.calling.CallUiState
import com.squads.app.calling.media.AudioRoute
import com.squads.app.calling.media.CallQuality
import com.squads.app.calling.media.CallStats
import com.squads.app.calling.media.RemoteVideoStream
import com.squads.app.calling.signaling.CallParticipant
import com.squads.app.calls.R
import com.squads.app.viewmodel.CallViewModel
import kotlinx.coroutines.delay
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.VideoTrack
import kotlin.math.roundToInt

private val CALL_BG = Color(0xFF14161D)
private val CALL_SURFACE = Color(0xFF232734)
private val CALL_GREEN = Color(0xFF107C10)
private val CALL_AMBER = Color(0xFFFFB900)
private val CALL_RED = Color(0xFFD13438)

@Composable
fun rememberPermissionRunner(
    permission: String,
    required: Boolean = true,
): (action: () -> Unit) -> Unit {
    val context = LocalContext.current
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = pendingAction
            pendingAction = null
            if (granted || !required) action?.invoke()
        }
    return remember(context, launcher, permission) {
        { action ->
            val granted = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                action()
            } else {
                pendingAction = action
                launcher.launch(permission)
            }
        }
    }
}

@Composable
fun rememberAudioPermissionRunner(): (action: () -> Unit) -> Unit = rememberPermissionRunner(Manifest.permission.RECORD_AUDIO)

/** Asks for the microphone, then for notifications: an incoming call rings through one. A call can start without them. */
@Composable
fun rememberCallPermissionRunner(): (action: () -> Unit) -> Unit {
    val microphone = rememberAudioPermissionRunner()
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return microphone
    val notifications = rememberPermissionRunner(Manifest.permission.POST_NOTIFICATIONS, required = false)
    return remember(microphone, notifications) { { action -> microphone { notifications(action) } } }
}

@Composable
fun rememberCameraPermissionRunner(): (action: () -> Unit) -> Unit = rememberPermissionRunner(Manifest.permission.CAMERA)

/**
 * Global call overlay mounted on top of [com.squads.app.ui.SquadsApp]:
 * shows IncomingCallOverlay, full-screen ActiveCallScreen, or compact ActiveCallBanner when minimized.
 */
@Composable
fun CallOverlayHost(
    callViewModel: CallViewModel,
    inPip: Boolean = false,
) {
    if (inPip) {
        val state by callViewModel.uiState.collectAsState()
        val streams by callViewModel.remoteVideoStreams.collectAsState()
        val local by callViewModel.localVideoTrack.collectAsState()
        val active = streams.filter { it.mid in state.subscribedRemoteMids }
        val remote = active.firstOrNull { it.isScreenShare } ?: active.firstOrNull()
        val track = remote?.track ?: local?.takeIf { state.isCameraOn }
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
            if (state.phase is CallPhase.Connected && track != null && !state.recovering) {
                VideoRendererView(
                    track,
                    callViewModel.eglContext,
                    Modifier.fillMaxSize(),
                    mirror = remote == null && state.isFrontCamera,
                    scalingType = org.webrtc.RendererCommon.ScalingType.SCALE_ASPECT_FIT,
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(if (state.recovering || state.phase is CallPhase.Outgoing) "Reconnecting…" else "Squads", color = Color.White)
                }
            }
        }
        return
    }
    var failure by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(callViewModel) {
        callViewModel.errors.collect { error -> failure = error }
    }
    val noticeContext = LocalContext.current
    LaunchedEffect(callViewModel) {
        callViewModel.notices.collect { Toast.makeText(noticeContext, it, Toast.LENGTH_LONG).show() }
    }
    failure?.let { message ->
        AlertDialog(
            onDismissRequest = { failure = null },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { failure = null }) { Text("OK") } },
        )
    }
    val state by callViewModel.uiState.collectAsState()
    val localVideoTrack by callViewModel.localVideoTrack.collectAsState()
    val remoteVideoStreams by callViewModel.remoteVideoStreams.collectAsState()
    val withMicPermission = rememberAudioPermissionRunner()
    val withCameraPermission = rememberCameraPermissionRunner()

    when (val phase = state.phase) {
        is CallPhase.Idle -> Unit
        is CallPhase.IncomingRinging -> {
            // Its own window, because an open sheet or dialog would cover the page.
            Dialog(
                onDismissRequest = {},
                properties =
                    DialogProperties(
                        dismissOnBackPress = false,
                        dismissOnClickOutside = false,
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                    ),
            ) {
                IncomingCallOverlay(
                    phase = phase,
                    onAccept = { withMicPermission { callViewModel.acceptIncoming() } },
                    onDecline = { callViewModel.declineIncoming() },
                )
            }
        }
        else -> {
            if (state.isMinimized && phase !is CallPhase.Ended) {
                ActiveCallBanner(
                    state = state,
                    onExpand = { callViewModel.setMinimized(false) },
                    onToggleMute = { callViewModel.toggleMute() },
                    onHangUp = { callViewModel.hangUp() },
                )
            } else {
                BackHandler(enabled = phase !is CallPhase.Ended) { callViewModel.setMinimized(true) }
                ActiveCallScreen(
                    state = state,
                    localVideoTrack = localVideoTrack,
                    remoteVideoStreams = remoteVideoStreams,
                    eglContextProvider = { callViewModel.eglContext },
                    onMinimize = { callViewModel.setMinimized(true) },
                    onToggleMute = { callViewModel.toggleMute() },
                    onToggleCamera = {
                        if (state.isCameraOn) {
                            callViewModel.toggleCamera()
                        } else {
                            withCameraPermission { callViewModel.toggleCamera() }
                        }
                    },
                    onSwitchCamera = { callViewModel.switchCamera() },
                    onSelectRoute = { callViewModel.selectAudioRoute(it) },
                    onHangUp = { callViewModel.hangUp() },
                    onAdmit = { callViewModel.admit(it) },
                )
            }
            if (state.isNearEar && !state.isCameraOn && phase !is CallPhase.Ended) {
                // Blocks accidental cheek touches and blacks out the OLED screen if OEM wake lock is slow.
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {},
                            ),
                )
            }
        }
    }
}

@Composable
private fun IncomingCallOverlay(
    phase: CallPhase.IncomingRinging,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    Surface(
        color = CALL_BG,
        contentColor = Color.White,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 32.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(40.dp))
                Avatar(
                    name = phase.callerName,
                    size = 112.dp,
                    userId = phase.callerMri.removePrefix("8:orgid:"),
                )
                Spacer(Modifier.height(24.dp))
                Text(
                    text = phase.callerName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = phase.subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = 0.72f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FloatingActionButton(
                        onClick = onDecline,
                        containerColor = CALL_RED,
                        contentColor = Color.White,
                        shape = CircleShape,
                        modifier = Modifier.size(68.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_call_phone_off), contentDescription = "Decline", modifier = Modifier.size(30.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Decline", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium)
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FloatingActionButton(
                        onClick = onAccept,
                        containerColor = CALL_GREEN,
                        contentColor = Color.White,
                        shape = CircleShape,
                        modifier = Modifier.size(68.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_call_phone), contentDescription = "Answer", modifier = Modifier.size(30.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Answer", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActiveCallScreen(
    state: CallUiState,
    localVideoTrack: VideoTrack?,
    remoteVideoStreams: List<RemoteVideoStream>,
    eglContextProvider: () -> EglBase.Context,
    onMinimize: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleCamera: () -> Unit,
    onSwitchCamera: () -> Unit,
    onSelectRoute: (AudioRoute) -> Unit,
    onHangUp: () -> Unit,
    onAdmit: (String) -> Unit,
) {
    val phase = state.phase
    val title =
        when (phase) {
            is CallPhase.Outgoing -> phase.title
            is CallPhase.InLobby -> phase.title
            is CallPhase.Connected -> phase.title
            is CallPhase.Ended -> phase.title
            else -> "Call"
        }
    val photoUserId =
        when (phase) {
            is CallPhase.Outgoing -> phase.photoUserId
            is CallPhase.Connected -> phase.photoUserId
            else -> null
        }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(phase) {
        if (phase is CallPhase.Connected) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000)
            }
        }
    }

    val statusText =
        when (phase) {
            is CallPhase.Outgoing -> phase.status
            is CallPhase.InLobby -> "Waiting in lobby…"
            is CallPhase.Connected ->
                if (state.recovering) {
                    "Reconnecting…"
                } else {
                    formatDuration(
                        (nowMs - phase.connectedAtMs).coerceAtLeast(0L),
                    )
                }
            is CallPhase.Ended -> phase.reason
            else -> ""
        }

    var showParticipants by remember { mutableStateOf(false) }
    var showAudioPicker by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    var hudVisible by remember { mutableStateOf(true) }

    val activeScreenShare =
        remember(remoteVideoStreams, state.subscribedRemoteMids, state.participants) {
            val hasSharer = state.participants.any { it.screenSourceId != null }
            remoteVideoStreams.firstOrNull { stream ->
                stream.isScreenShare && (stream.mid in state.subscribedRemoteMids || (state.subscribedRemoteMids.isEmpty() && hasSharer))
            }
        }
    val activeRemoteCameras =
        remember(remoteVideoStreams, state.subscribedRemoteMids) {
            remoteVideoStreams.filter { stream ->
                !stream.isScreenShare && stream.mid in state.subscribedRemoteMids
            }
        }
    val hasRemoteVisual = activeScreenShare != null || activeRemoteCameras.isNotEmpty()
    val keepScreenOn = (hasRemoteVisual || state.isCameraOn) && !state.isNearEar && phase !is CallPhase.Ended
    val hostView = LocalView.current

    DisposableEffect(hostView, keepScreenOn) {
        if (keepScreenOn) hostView.keepScreenOn = true
        onDispose {
            if (keepScreenOn) hostView.keepScreenOn = false
        }
    }

    LaunchedEffect(activeScreenShare != null, hudVisible, showStats) {
        if (activeScreenShare == null) {
            hudVisible = true
        } else if (hudVisible && !showStats) {
            delay(4_000)
            hudVisible = false
        }
    }

    val controlsVisible = hudVisible || !hasRemoteVisual || phase is CallPhase.Ended

    Surface(
        color = CALL_BG,
        contentColor = Color.White,
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Background video stage: screen share (pinch/double-tap zoom) or remote camera grid
            if (activeScreenShare != null) {
                val egl = remember { eglContextProvider() }
                ZoomableScreenShareView(
                    track = activeScreenShare.track,
                    eglContext = egl,
                    onToggleHud = { hudVisible = !hudVisible },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (activeRemoteCameras.isNotEmpty()) {
                val egl = remember { eglContextProvider() }
                RemoteVideoGrid(
                    streams = activeRemoteCameras,
                    eglContext = egl,
                    onToggleHud = { hudVisible = !hudVisible },
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Draggable local camera PiP preview
            if (localVideoTrack != null && state.isCameraOn && phase !is CallPhase.Ended) {
                val egl = remember { eglContextProvider() }
                var pipOffset by remember { mutableStateOf(Offset.Zero) }
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(top = 64.dp, end = 16.dp)
                            .offset { IntOffset(pipOffset.x.roundToInt(), pipOffset.y.roundToInt()) }
                            .size(width = 112.dp, height = 156.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black)
                            .pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    pipOffset = Offset(pipOffset.x + dragAmount.x, pipOffset.y + dragAmount.y)
                                }
                            },
                ) {
                    VideoRendererView(
                        track = localVideoTrack,
                        eglContext = egl,
                        mirror = state.isFrontCamera,
                        zOrderMediaOverlay = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // Foreground HUD (top bar, optional audio avatar, bottom controls)
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Top bar
                AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (phase !is CallPhase.Ended) {
                                IconButton(onClick = onMinimize) {
                                    Icon(
                                        painterResource(R.drawable.ic_call_chevron_down),
                                        contentDescription = "Minimize",
                                        tint = Color.White,
                                    )
                                }
                            } else {
                                Spacer(Modifier.size(48.dp))
                            }
                            val qualityColor =
                                when (state.callStats.quality) {
                                    CallQuality.GOOD -> CALL_GREEN
                                    CallQuality.FAIR -> CALL_AMBER
                                    CallQuality.POOR -> CALL_RED
                                    CallQuality.UNKNOWN -> CALL_GREEN
                                }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier =
                                    Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable(enabled = phase is CallPhase.Connected) { showStats = !showStats }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                if (activeScreenShare != null) {
                                    Icon(
                                        painterResource(R.drawable.ic_call_screen_share),
                                        contentDescription = null,
                                        tint = qualityColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Screen share · $statusText", style = MaterialTheme.typography.labelMedium, color = Color.White)
                                } else if (phase is CallPhase.Connected && phase.iceConnected) {
                                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(qualityColor))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (hasRemoteVisual) "$title · $statusText" else "Connected",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.85f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (state.isCameraOn) {
                                    IconButton(onClick = onSwitchCamera) {
                                        Icon(
                                            painterResource(R.drawable.ic_call_camera_rotate),
                                            contentDescription = "Switch camera",
                                            tint = Color.White,
                                        )
                                    }
                                }
                                if (state.participants.isNotEmpty()) {
                                    IconButton(onClick = { showParticipants = true }) {
                                        Icon(
                                            painterResource(R.drawable.ic_call_users),
                                            contentDescription = "Participants",
                                            tint = Color.White,
                                        )
                                    }
                                } else if (!state.isCameraOn) {
                                    Spacer(Modifier.size(48.dp))
                                }
                            }
                        }

                        if (showStats && phase is CallPhase.Connected) {
                            CallStatsPill(stats = state.callStats)
                        }
                    }
                }

                // Center peer avatar + status (hidden when remote video / screen share fills stage)
                if (!hasRemoteVisual) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Avatar(
                            name = title,
                            size = 116.dp,
                            userId = photoUserId,
                        )
                        Spacer(Modifier.height(24.dp))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White.copy(alpha = 0.75f),
                        )
                        if (state.participants.size > 1) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "${state.participants.size} participants",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }

                // Bottom call controls
                AnimatedVisibility(
                    visible = controlsVisible && phase !is CallPhase.Ended,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CallControlButton(
                            icon = if (state.isMuted) R.drawable.ic_call_microphone_off else R.drawable.ic_call_microphone,
                            label = if (state.isMuted) "Unmute" else "Mute",
                            highlighted = state.isMuted,
                            onClick = onToggleMute,
                        )

                        CallControlButton(
                            icon = if (state.isCameraOn) R.drawable.ic_call_video else R.drawable.ic_call_video_off,
                            label = if (state.isCameraOn) "Camera" else "Camera off",
                            highlighted = state.isCameraOn,
                            onClick = onToggleCamera,
                        )

                        CallControlButton(
                            icon = routeIcon(state.activeRoute),
                            label = state.activeRoute.displayName,
                            highlighted = state.activeRoute == AudioRoute.SPEAKER || state.activeRoute == AudioRoute.BLUETOOTH,
                            onClick = {
                                if (state.availableRoutes.size > 2) {
                                    showAudioPicker = true
                                } else {
                                    val next =
                                        if (state.activeRoute == AudioRoute.SPEAKER) AudioRoute.EARPIECE else AudioRoute.SPEAKER
                                    onSelectRoute(next)
                                }
                            },
                        )

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            FloatingActionButton(
                                onClick = onHangUp,
                                containerColor = CALL_RED,
                                contentColor = Color.White,
                                shape = CircleShape,
                                modifier = Modifier.size(60.dp),
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_call_phone_off),
                                    contentDescription = "End call",
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text("End", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (phase is CallPhase.Ended) {
                    Spacer(Modifier.height(88.dp))
                }
            }

            val waiting = state.participants.filter { it.inLobby }
            if (state.canAdmit && waiting.isNotEmpty() && phase is CallPhase.Connected) {
                LobbyBanner(
                    waiting = waiting,
                    onAdmit = onAdmit,
                    onView = { showParticipants = true },
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding()
                            .padding(top = 72.dp, start = 24.dp, end = 24.dp),
                )
            }
        }
    }

    if (showParticipants) {
        ModalBottomSheet(onDismissRequest = { showParticipants = false }) {
            ParticipantsSheet(state.participants, state.canAdmit, onAdmit)
        }
    }

    if (showAudioPicker) {
        AlertDialog(
            onDismissRequest = { showAudioPicker = false },
            title = { Text("Audio output") },
            text = {
                Column {
                    state.availableRoutes.forEach { route ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showAudioPicker = false
                                        onSelectRoute(route)
                                    }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(painterResource(routeIcon(route)), contentDescription = null)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                route.displayName,
                                fontWeight = if (route == state.activeRoute) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioPicker = false }) { Text("Close") }
            },
        )
    }
}

@Composable
private fun ActiveCallBanner(
    state: CallUiState,
    onExpand: () -> Unit,
    onToggleMute: () -> Unit,
    onHangUp: () -> Unit,
) {
    val phase = state.phase
    val title =
        when (phase) {
            is CallPhase.Outgoing -> "${phase.title} · ${phase.status}"
            is CallPhase.InLobby -> "${phase.title} · Lobby"
            is CallPhase.Connected -> if (state.recovering) "${phase.title} · Reconnecting…" else "${phase.title} · Active"
            else -> "Call"
        }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Surface(
            color = CALL_GREEN,
            contentColor = Color.White,
            shape = RoundedCornerShape(20.dp),
            shadowElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onExpand),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_call_phone_call), contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onToggleMute, modifier = Modifier.size(36.dp)) {
                    Icon(
                        painterResource(if (state.isMuted) R.drawable.ic_call_microphone_off else R.drawable.ic_call_microphone),
                        contentDescription = "Mute",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onHangUp, modifier = Modifier.size(36.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_call_phone_off),
                        contentDescription = "Hang up",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CallControlButton(
    @DrawableRes icon: Int,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = if (highlighted) Color.White else CALL_SURFACE,
            contentColor = if (highlighted) CALL_BG else Color.White,
            modifier = Modifier.size(58.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), contentDescription = label, modifier = Modifier.size(26.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(label, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun LobbyBanner(
    waiting: List<CallParticipant>,
    onAdmit: (String) -> Unit,
    onView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val single = waiting.singleOrNull()
    Surface(modifier = modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = CALL_SURFACE, contentColor = Color.White) {
        Row(modifier = Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (single != null) "${single.displayName} is in the lobby" else "${waiting.size} people are in the lobby",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { if (single != null) onAdmit(single.mri) else onView() }) {
                Text(if (single != null) "Admit" else "View", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun ParticipantsSheet(
    participants: List<CallParticipant>,
    canAdmit: Boolean,
    onAdmit: (String) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Text(
            "Participants (${participants.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(12.dp))
        participants.sortedByDescending { it.inLobby }.forEach { p ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(name = p.displayName, size = 36.dp, userId = p.mri.removePrefix("8:orgid:"))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(p.displayName, style = MaterialTheme.typography.bodyLarge)
                    if (p.inLobby) {
                        Text("In lobby", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (p.inLobby && canAdmit) {
                    Button(onClick = { onAdmit(p.mri) }) { Text("Admit") }
                } else if (p.isMuted) {
                    Icon(
                        painterResource(R.drawable.ic_call_microphone_off),
                        contentDescription = "Muted",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun routeIcon(route: AudioRoute): Int =
    when (route) {
        AudioRoute.SPEAKER -> R.drawable.ic_call_volume
        AudioRoute.BLUETOOTH -> R.drawable.ic_call_bluetooth
        AudioRoute.WIRED -> R.drawable.ic_call_headphones
        AudioRoute.EARPIECE -> R.drawable.ic_call_phone_call
    }

private fun formatDuration(durationMs: Long): String {
    val totalSec = durationMs / 1000
    val hours = totalSec / 3600
    val mins = (totalSec % 3600) / 60
    val secs = totalSec % 60
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, mins, secs)
    } else {
        "%02d:%02d".format(mins, secs)
    }
}

@Composable
private fun CallStatsPill(stats: CallStats) {
    val parts =
        buildList {
            stats.videoCodec?.let { add(it) }
            stats.avcDecoders?.let { add(it) }
            if (stats.videoWidth != null && stats.videoHeight != null) {
                val fps = stats.videoFps?.let { "@${it}fps" } ?: ""
                add("${stats.videoWidth}×${stats.videoHeight}$fps")
            }
            stats.rttMs?.let { add("RTT ${it}ms") }
            stats.packetLossPct?.let { add("loss $it%") }
        }
    if (parts.isEmpty()) return
    Surface(
        color = Color.Black.copy(alpha = 0.65f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.padding(top = 4.dp),
    ) {
        Text(
            text = parts.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.9f),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ZoomableScreenShareView(
    track: VideoTrack,
    eglContext: EglBase.Context,
    onToggleHud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var scale by remember(track) { mutableFloatStateOf(1f) }
    var offset by remember(track) { mutableStateOf(Offset.Zero) }
    var firstFrameRendered by remember(track) { mutableStateOf(false) }

    Box(
        modifier =
            modifier
                .background(Color.Black)
                .pointerInput(track) {
                    detectTapGestures(
                        onTap = { onToggleHud() },
                        onDoubleTap = {
                            if (scale > 1.2f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2.5f
                            }
                        },
                    )
                }.pointerInput(track) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = nextScale
                        offset = if (nextScale > 1f) offset + pan else Offset.Zero
                    }
                },
    ) {
        VideoRendererView(
            track = track,
            eglContext = eglContext,
            scalingType = RendererCommon.ScalingType.SCALE_ASPECT_FIT,
            onFirstFrameRendered = { firstFrameRendered = true },
            modifier =
                Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
        )
        if (!firstFrameRendered) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                Spacer(Modifier.height(10.dp))
                Text("Loading screen share…", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f))
            }
        }
    }
}

@Composable
private fun RemoteVideoGrid(
    streams: List<RemoteVideoStream>,
    eglContext: EglBase.Context,
    onToggleHud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tapModifier =
        Modifier.pointerInput(Unit) {
            detectTapGestures(onTap = { onToggleHud() })
        }
    if (streams.size == 1) {
        VideoRendererView(
            track = streams.first().track,
            eglContext = eglContext,
            modifier = modifier.then(tapModifier),
        )
    } else {
        Column(modifier = modifier.background(Color.Black).then(tapModifier), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            streams.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    rowItems.forEach { stream ->
                        VideoRendererView(
                            track = stream.track,
                            eglContext = eglContext,
                            modifier = Modifier.weight(1f).fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}
