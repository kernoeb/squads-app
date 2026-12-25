package com.squads.app.viewmodel

import androidx.lifecycle.ViewModel
import com.squads.app.calling.CallEngine
import com.squads.app.calling.CallUiState
import com.squads.app.calling.media.AudioRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class CallViewModel
    @Inject
    constructor(
        private val callEngine: CallEngine,
    ) : ViewModel() {
        val uiState: StateFlow<CallUiState> = callEngine.uiState
        val localVideoTrack = callEngine.localVideoTrack
        val remoteVideoStreams = callEngine.remoteVideoStreams
        val eglContext get() = callEngine.eglContext
        val isGuest get() = callEngine.isGuest
        val hidesApp get() = callEngine.hidesApp
        val errors = callEngine.errors
        val notices = callEngine.notices

        fun startEchoTestCall() = callEngine.startEchoTestCall()

        fun callUser(
            peerObjectId: String,
            displayName: String,
            chatId: String? = null,
            startWithVideo: Boolean = false,
        ) = callEngine.callUser(peerObjectId, displayName, chatId, startWithVideo)

        fun joinMeeting(
            meetingUrl: String,
            title: String,
        ): Boolean = callEngine.joinMeeting(meetingUrl, title)

        fun acceptIncoming() = callEngine.acceptIncoming()

        fun declineIncoming() = callEngine.declineIncoming()

        fun admit(mri: String) = callEngine.admit(mri)

        fun toggleMute() = callEngine.toggleMute()

        fun toggleCamera() = callEngine.toggleCamera()

        fun switchCamera() = callEngine.switchCamera()

        fun selectAudioRoute(route: AudioRoute) = callEngine.selectAudioRoute(route)

        fun cycleSpeaker() = callEngine.cycleSpeaker()

        fun setMinimized(minimized: Boolean) = callEngine.setMinimized(minimized)

        fun hangUp() = callEngine.hangUp()
    }
