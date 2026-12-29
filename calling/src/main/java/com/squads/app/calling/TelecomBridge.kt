package com.squads.app.calling

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import com.squads.app.calling.media.AudioRoute
import com.squads.app.calling.media.AudioRouteManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** One Telecom lifetime per Teams call. Commands may arrive before Android adds the call. */
@Singleton
class TelecomBridge
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val routes: AudioRouteManager,
    ) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val manager by lazy {
            CallsManager(context).also {
                it.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING)
            }
        }

        private class Session(
            val incoming: Boolean,
        ) {
            val commands = Channel<suspend CallControlScope.() -> Unit>(Channel.UNLIMITED)

            @Volatile var answered = false

            val endpoints = MutableStateFlow(emptyList<CallEndpointCompat>())
            var inactive = false
            var muted = false
        }

        @Volatile private var session: Session? = null

        fun begin(
            title: String,
            incoming: Boolean,
            video: Boolean,
            answer: () -> Unit,
            hangUp: () -> Unit,
            mute: (muted: Boolean, onHold: Boolean) -> Unit,
        ) {
            if (context.checkSelfPermission(Manifest.permission.MANAGE_OWN_CALLS) != PackageManager.PERMISSION_GRANTED) return
            if (android.os.Build.VERSION.SDK_INT >= 33 && !context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELECOM)) return
            val call = Session(incoming)
            session = call
            routes.telecomRoute = { pick ->
                call.commands.trySend {
                    val devices =
                        call.endpoints.value.ifEmpty {
                            withTimeoutOrNull(1500L) { call.endpoints.first { it.isNotEmpty() } }
                                ?: emptyList()
                        }
                    val route = pick(devices.mapNotNull { it.route() })
                    if (session === call) devices.firstOrNull { it.route() == route }?.let { requestEndpointChange(it) }
                }
            }
            scope.launch {
                try {
                    if (session !== call) return@launch
                    val attributes =
                        CallAttributesCompat(
                            displayName = title,
                            address = Uri.parse("sip:teams"),
                            direction = if (incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
                            callType = if (video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
                            callCapabilities = 0,
                        )
                    manager.addCall(
                        attributes,
                        onAnswer = {
                            if (session === call && !call.answered) {
                                call.answered = true
                                answer()
                            }
                        },
                        onDisconnect = { if (session === call) hangUp() },
                        onSetActive = {
                            call.inactive = false
                            if (session === call) mute(call.muted, false)
                        },
                        onSetInactive = {
                            call.inactive = true
                            if (session === call) mute(call.muted, true)
                        },
                    ) {
                        Log.i("SquadsTelecom", "Call registered")
                        if (session === call) {
                            launch {
                                currentCallEndpoint.collect { endpoint ->
                                    if (session === call) endpoint.route()?.let(routes::telecomSelected)
                                }
                            }
                            launch {
                                availableEndpoints.collect { devices ->
                                    call.endpoints.value = devices
                                    if (session === call) routes.telecomAvailable(devices.mapNotNull { it.route() }.distinct())
                                }
                            }
                            launch {
                                isMuted.collect {
                                    call.muted = it
                                    if (session === call) mute(it, call.inactive)
                                }
                            }
                        }
                        launch { for (command in call.commands) command(this@addCall) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("SquadsTelecom", "Call registration failed: ${e.javaClass.simpleName}")
                    if (session === call) hangUp()
                } finally {
                    call.commands.close()
                }
            }
        }

        /** Telecom has no unmute for apps, but it follows Android's own microphone switch. */
        fun unmute() {
            session?.muted = false
            runCatching { context.getSystemService(AudioManager::class.java)?.isMicrophoneMute = false }
        }

        fun connected() {
            val call = session ?: return
            call.commands.trySend {
                if (session !== call || call.answered) return@trySend
                call.answered = true
                val result = if (call.incoming) answer(CallAttributesCompat.CALL_TYPE_AUDIO_CALL) else setActive()
                if (result is CallControlResult.Error) Log.w("SquadsTelecom", "Activation failed: ${result.errorCode}")
            }
        }

        fun finish(declined: Boolean) {
            val call = session ?: return
            session = null
            call.commands.trySend {
                disconnect(DisconnectCause(if (declined) DisconnectCause.REJECTED else DisconnectCause.LOCAL))
            }
            call.commands.close()
        }

        private fun CallEndpointCompat.route(): AudioRoute? =
            when (type) {
                CallEndpointCompat.TYPE_EARPIECE -> AudioRoute.EARPIECE
                CallEndpointCompat.TYPE_BLUETOOTH -> AudioRoute.BLUETOOTH
                CallEndpointCompat.TYPE_WIRED_HEADSET -> AudioRoute.WIRED
                CallEndpointCompat.TYPE_SPEAKER -> AudioRoute.SPEAKER
                else -> null
            }
    }
