package com.squads.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.squads.app.auth.AuthManager
import com.squads.app.calling.CallEngine
import com.squads.app.calling.CallEvent
import com.squads.app.calling.CallHost
import com.squads.app.calling.CallUser
import com.squads.app.calling.signaling.MeetingUrlParser
import com.squads.app.data.HttpException
import com.squads.app.data.RegionConfig
import com.squads.app.data.TeamsApiClient
import com.squads.app.data.TrouterClient
import com.squads.app.data.graphProfilePhotoUrl
import com.squads.app.ui.calling.CallOverlayHost
import com.squads.app.ui.calling.LocalCallAvatar
import com.squads.app.ui.calling.rememberAudioPermissionRunner
import com.squads.app.ui.calling.rememberCameraPermissionRunner
import com.squads.app.ui.components.Avatar
import com.squads.app.viewmodel.CallViewModel
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

typealias CallLifecycle = CallEngine

@Singleton
class CallInbox
    @Inject
    constructor() {
        internal val events = MutableSharedFlow<CallEvent>(extraBufferCapacity = 64)

        fun callback(
            url: String,
            payload: JSONObject,
        ): Boolean {
            if ("callAgent/" !in url) return false
            val headers = payload.optJSONObject("headers")
            val encoding =
                headers
                    ?.keys()
                    ?.asSequence()
                    ?.firstOrNull { it.equals("content-encoding", true) }
                    ?.let { headers.optString(it) }
            events.tryEmit(CallEvent.CallCallback(url, encoding, payload.optString("body")))
            return true
        }

        fun incoming(body: JSONObject): Boolean {
            when (body.optInt("evt", -1)) {
                107, 109 -> events.tryEmit(CallEvent.IncomingCallPush(body.toString()))
                else -> return false
            }
            return true
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class CallModule {
    @Binds abstract fun host(adapter: TeamsCallHost): CallHost
}

class TeamsCallHost
    @Inject
    constructor(
        private val api: TeamsApiClient,
        private val auth: AuthManager,
        private val config: RegionConfig,
        private val socket: TrouterClient,
        private val network: ValidatedNetwork,
        inbox: CallInbox,
    ) : CallHost {
        override val events = inbox.events
        override val region get() = config.region
        override val validatedNetwork get() = network.handle
        override val currentEpid get() = socket.currentEpid
        override val currentSurl get() = socket.currentSurl
        override val isDemoMode get() = auth.isDemoMode
        override val isGuest get() = auth.activeTenantId.value != null

        override fun connectForCall() = socket.connectForCall()

        override val registered = socket.isConnected

        override fun describe(error: Throwable) = (error as? HttpException)?.summary ?: error.javaClass.simpleName

        override suspend fun getMe() = api.getMe().let { CallUser(it.id, it.displayName) }

        override suspend fun getIc3Token() = api.getIc3Token()

        override suspend fun httpGet(
            url: String,
            token: String,
            headers: Map<String, String>,
        ) = api.httpGet(url, token, headers)

        override suspend fun httpPostRaw(
            url: String,
            body: String,
            contentType: String,
            headers: Map<String, String>,
            token: String,
        ) = api.httpPostRaw(url, body, contentType, headers, token)

        override suspend fun httpDeleteRaw(
            url: String,
            body: String,
            contentType: String,
            headers: Map<String, String>,
            token: String,
        ) = api.httpPostRaw(url, body, contentType, headers, token, method = "DELETE")
    }

@Composable
fun CallingOverlay(app: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalCallAvatar provides { name, size, id -> Avatar(name = name, size = size, photoUrl = id?.let(::graphProfilePhotoUrl)) },
    ) {
        val model: CallViewModel = hiltViewModel()
        val hidesApp by model.hidesApp.collectAsState()
        val saved = rememberSaveableStateHolder()
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            // On a locked phone the app is not even composed: an open sheet has its own window and would show.
            if (!hidesApp) saved.SaveableStateProvider("app", app)
            CallOverlayHost(model, rememberCallPip(model))
        }
    }
}

@Composable
fun CallButtons(
    peer: String,
    title: String,
    chat: String,
) {
    val vm: CallViewModel = hiltViewModel()
    val mic = rememberAudioPermissionRunner()
    val camera = rememberCameraPermissionRunner()
    IconButton(onClick = { mic { vm.callUser(peer, title, chat) } }) { Icon(painterResource(R.drawable.ic_phone), "Audio call") }
    IconButton(onClick = {
        mic { camera { vm.callUser(peer, title, chat, true) } }
    }) { Icon(painterResource(R.drawable.ic_video), "Video call") }
}

@Composable
fun JoinMeeting(
    url: String?,
    title: String,
    onJoin: () -> Unit,
): Boolean {
    if (url == null || MeetingUrlParser.parse(url) == null) return false
    val vm: CallViewModel = hiltViewModel()
    // The calendar is always the home organization's, but a call uses the identity of the active one.
    if (vm.isGuest) return false
    val mic = rememberAudioPermissionRunner()
    Button(onClick = {
        mic {
            vm.joinMeeting(url, title)
            onJoin()
        }
    }) { Text("Join meeting") }
    return true
}
