package com.squads.app.data

import android.os.SystemClock
import android.util.Log
import com.squads.app.auth.AuthManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "Trouter"
private const val REGISTRAR_RENEW_INTERVAL_MS = 45 * 60 * 1000L
private const val HANDSHAKE_TIMEOUT_MS = 60_000L

@Singleton
class TrouterClient
    @Inject
    constructor(
        private val httpClient: OkHttpClient,
        private val api: TeamsApiClient,
        private val callInbox: com.squads.app.CallInbox,
        private val networkMonitor: NetworkMonitor,
        private val authManager: AuthManager,
        private val regionConfig: RegionConfig,
    ) {
        private val isDemoMode: Boolean
            get() = authManager.isDemoMode

        sealed class Event {
            data class NewMessage(
                val chatId: String,
                val messageId: String,
                val senderName: String,
                val previewText: String = "",
                val senderMri: String = "",
                val isUpdate: Boolean = false,
            ) : Event()

            data class Typing(
                val chatId: String,
                val senderName: String,
            ) : Event()

            data class PresenceChanged(
                val userId: String,
                val availability: String,
            ) : Event()

            data class ReadHorizonUpdate(
                val chatId: String,
                val marker: ReadMarker?,
            ) : Event()

            data object Connected : Event()

            data object Disconnected : Event()
        }

        private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 64)
        val events: SharedFlow<Event> = _events

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected

        @Volatile
        private var ws: WebSocket? = null
        internal val currentEpid get() = epid
        internal val currentSurl get() = trouterSurl?.takeIf { _isConnected.value }

        private var epid = UUID.randomUUID().toString()

        @Volatile
        private var reconnectUrl: String? = null

        @Volatile
        private var trouterSurl: String? = null

        @Volatile
        private var scope: CoroutineScope? = null

        @Volatile
        private var backoffMs = 1000L

        @Volatile
        private var backgroundMode = false

        @Volatile private var lastInboundMs = 0L
        private var reconnectJob: Job? = null
        private var heartbeatJob: Job? = null
        private var registrarRenewalJob: Job? = null

        fun setBackgroundMode(inBackground: Boolean) {
            backgroundMode = inBackground
        }

        private val wsClient: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                // OkHttp checks WebSocket pong independently of Socket.IO application traffic.
                .pingInterval(45, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
        }

        @Synchronized
        fun start() {
            if (isDemoMode || scope != null) return
            reconnectUrl = null
            backoffMs = 1000L
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val owner = requireNotNull(scope)
            val routes = networkMonitor.validatedRoute
            val initialRoute = routes.value
            owner.launch {
                var previous = initialRoute
                var observedRoute = initialRoute != null
                routes.collectLatest { route ->
                    val old = previous
                    previous = route
                    if (route == null || route == old) return@collectLatest
                    delay(750L)
                    synchronized(this@TrouterClient) {
                        if (scope !== owner || routes.value != route) return@synchronized
                        // First validation can race with a healthy initial handshake.
                        if (old == null && initialRoute == null && ws != null && !observedRoute) {
                            observedRoute = true
                            return@synchronized
                        }
                        observedRoute = true
                        reconnectJob?.cancel()
                        reconnectJob = null
                        val stale = ws
                        handleDisconnect(shouldReconnect = false)
                        stale?.cancel()
                        reconnectUrl = null
                        backoffMs = 1000L
                        Log.d(TAG, "Validated default route changed; reconnecting")
                        connect()
                    }
                }
            }
            connect()
        }

        // A user-initiated call should not wait behind a background DNS retry.
        @Synchronized
        internal fun connectForCall() {
            if (scope == null) {
                start()
                return
            }
            if (ws != null || isDemoMode) return
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectUrl = null
            backoffMs = 1000L
            connect()
        }

        @Synchronized
        fun stop() {
            heartbeatJob?.cancel()
            registrarRenewalJob?.cancel()
            reconnectJob?.cancel()
            reconnectJob = null
            ws?.close(1000, null)
            ws = null
            trouterSurl = null
            _isConnected.value = false
            scope?.cancel()
            scope = null
        }

        private fun connect() {
            val baseUrl = reconnectUrl ?: regionConfig.trouterDefaultUrl()
            val tc =
                JSONObject().apply {
                    put("cv", "2026.07.01.1")
                    put("ua", "TeamsCDL")
                    put("hr", "")
                    put("v", "0.1.0")
                }
            val params =
                buildString {
                    append("tc=").append(URLEncoder.encode(tc.toString(), "UTF-8"))
                    append("&timeout=60")
                    append("&epid=").append(epid)
                    append("&ccid=")
                    append("&cor_id=").append(UUID.randomUUID())
                    append("&con_num=").append(System.currentTimeMillis()).append("_0")
                }

            val request =
                Request
                    .Builder()
                    .url("$baseUrl?$params")
                    .header("Origin", "https://teams.cloud.microsoft")
                    .build()

            Log.d(TAG, "Connecting to $baseUrl")
            // Track the handshake too: a failure can arrive before onOpen or after stop().
            val socket = wsClient.newWebSocket(request, TrouterListener())
            ws = socket
            // The socket has no read timeout, so a server that stops answering would leave it waiting forever.
            scope?.launch {
                delay(HANDSHAKE_TIMEOUT_MS)
                if (ws === socket && !_isConnected.value) {
                    Log.w(TAG, "Handshake timed out, reconnecting")
                    dropAndReconnect(socket)
                }
            }
        }

        private fun scheduleReconnect() {
            reconnectJob?.cancel()
            if (backoffMs >= 2000L) reconnectUrl = null
            reconnectJob =
                scope?.launch {
                    delay(backoffMs)
                    // Suspend without polling until network is available
                    networkMonitor.isOnline.first { it }
                    synchronized(this@TrouterClient) {
                        if (reconnectJob !== coroutineContext[Job] || ws != null) return@launch
                        backoffMs = (backoffMs * 2).coerceAtMost(60_000)
                        connect()
                    }
                }
        }

        // ─── Frame parsing (Socket.IO v0.9) ───────────────────────

        private fun frameData(frame: String): String {
            var colons = 0
            for (i in frame.indices) {
                if (frame[i] == ':' && ++colons == 3) return frame.substring(i + 1)
            }
            return ""
        }

        private fun frameSeq(frame: String): String? {
            val parts = frame.split(":", limit = 3)
            return if (parts.size >= 2) parts[1].replace("+", "") else null
        }

        private fun needsAck(frame: String): Boolean {
            val parts = frame.split(":", limit = 3)
            return parts.size >= 2 && "+" in parts[1]
        }

        // ─── WebSocket listener ────────────────────────────────────

        private inner class TrouterListener : WebSocketListener() {
            override fun onMessage(
                webSocket: WebSocket,
                text: String,
            ): Unit =
                synchronized(this@TrouterClient) {
                    if (ws !== webSocket) return@synchronized
                    lastInboundMs = SystemClock.elapsedRealtime()
                    when {
                        // Server connected → authenticate
                        text.startsWith("1::") -> authenticate(webSocket)

                        // trouter.connected → extract surl, register
                        "trouter.connected" in text -> handleConnected(webSocket, text)

                        // Ping → pong
                        "\"name\":\"ping\"" in text -> {
                            frameSeq(text)?.let { webSocket.send("6:::$it+[\"pong\"]") }
                        }

                        // Notification payload (type 3)
                        text.startsWith("3:::") -> handleNotification(webSocket, text.substring(4))

                        // message_loss → ACK
                        "message_loss" in text -> {
                            if (needsAck(text)) {
                                webSocket.send("6:::${frameSeq(text)}+[]")
                            }
                        }
                    }
                }

            override fun onFailure(
                webSocket: WebSocket,
                t: Throwable,
                response: Response?,
            ) = synchronized(this@TrouterClient) {
                if (ws !== webSocket) return@synchronized
                val isDns = t is java.net.UnknownHostException
                Log.e(TAG, "WebSocket failure: ${t.javaClass.simpleName}: ${t.message}")
                // DNS failure → wait longer before retrying
                if (isDns) backoffMs = backoffMs.coerceAtLeast(5000L)
                handleDisconnect(shouldReconnect = true)
            }

            // OkHttp calls onClosed only once we close too, so a close by the server must reconnect from here.
            override fun onClosing(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) {
                Log.d(TAG, "Server closed the socket: $code")
                dropAndReconnect(webSocket)
            }

            override fun onClosed(
                webSocket: WebSocket,
                code: Int,
                reason: String,
            ) = synchronized(this@TrouterClient) {
                if (ws !== webSocket) return@synchronized
                handleDisconnect(shouldReconnect = code != 1000)
            }
        }

        private fun handleDisconnect(shouldReconnect: Boolean) {
            heartbeatJob?.cancel()
            registrarRenewalJob?.cancel()
            ws = null
            if (_isConnected.compareAndSet(expect = true, update = false)) {
                Log.d(TAG, "Disconnected (reconnect=$shouldReconnect)")
                _events.tryEmit(Event.Disconnected)
            }
            if (shouldReconnect) scheduleReconnect()
        }

        // Does not wait for onFailure: on a phone it once never came after cancel(), and the app stayed offline.
        private fun dropAndReconnect(webSocket: WebSocket) {
            webSocket.cancel()
            synchronized(this) {
                if (ws === webSocket) handleDisconnect(shouldReconnect = true)
            }
        }

        // ─── Auth ──────────────────────────────────────────────────

        private fun authenticate(webSocket: WebSocket) {
            scope?.launch {
                try {
                    val token = api.getIc3Token()
                    val auth =
                        JSONObject().apply {
                            put("name", "user.authenticate")
                            put(
                                "args",
                                JSONArray().put(
                                    JSONObject().apply {
                                        put(
                                            "headers",
                                            JSONObject().apply {
                                                put("Authorization", "Bearer $token")
                                                put("X-MS-Migration", "True")
                                            },
                                        )
                                    },
                                ),
                            )
                        }
                    webSocket.send("5:::$auth")
                    Log.d(TAG, "Auth sent")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Auth failed", e)
                    dropAndReconnect(webSocket)
                }
            }
        }

        private fun handleConnected(
            webSocket: WebSocket,
            frame: String,
        ) {
            if (needsAck(frame)) {
                webSocket.send("6:::${frameSeq(frame)}+[]")
            }

            val data = JSONObject(frameData(frame))
            val args = data.getJSONArray("args").getJSONObject(0)
            val surl = args.getString("surl")
            reconnectUrl =
                args.optString("reconnectUrl").ifEmpty { null }?.let { url ->
                    if (TrouterUrlPolicy.isAllowedReconnectUrl(url)) {
                        url
                    } else {
                        val host = TrouterUrlPolicy.hostForLog(url)
                        Log.w(TAG, "Ignoring reconnectUrl with disallowed host $host")
                        null
                    }
                }

            if (!TrouterUrlPolicy.isAllowedSurl(surl)) {
                val host = TrouterUrlPolicy.hostForLog(surl)
                Log.w(TAG, "Rejecting surl with disallowed host $host")
                trouterSurl = null
                dropAndReconnect(webSocket)
                return
            }
            trouterSurl = surl

            scope?.launch {
                try {
                    register(surl)
                    synchronized(this@TrouterClient) {
                        if (ws !== webSocket) return@launch
                        _isConnected.value = true
                        backoffMs = 1000L
                        startHeartbeat(webSocket)
                        startRegistrarRenewal(webSocket, surl)
                    }
                    _events.emit(Event.Connected)
                    Log.d(TAG, "Connected & registered")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Register failed", e)
                    dropAndReconnect(webSocket)
                }
            }
        }

        // ─── Heartbeat ─────────────────────────────────────────────

        private fun startHeartbeat(webSocket: WebSocket) {
            heartbeatJob?.cancel()
            heartbeatJob =
                scope?.launch {
                    while (true) {
                        delay(heartbeatDelay(backgroundMode, SystemClock.elapsedRealtime() - lastInboundMs))
                        if (ws !== webSocket) return@launch
                        try {
                            if (!webSocket.send("2::")) {
                                dropAndReconnect(webSocket)
                                return@launch
                            }
                        } catch (_: Exception) {
                            dropAndReconnect(webSocket)
                            break
                        }
                    }
                }
        }

        /** Renews the Trouter registrar entry before its 3600s TTL expires on long-lived sockets. */
        private fun startRegistrarRenewal(
            webSocket: WebSocket,
            surl: String,
        ) {
            registrarRenewalJob?.cancel()
            registrarRenewalJob =
                scope?.launch {
                    while (true) {
                        delay(REGISTRAR_RENEW_INTERVAL_MS)
                        try {
                            register(surl)
                            Log.d(TAG, "Registrar renewed")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(TAG, "Registrar renewal failed: ${e.javaClass.simpleName}")
                            dropAndReconnect(webSocket)
                            break
                        }
                    }
                }
        }

        // ─── Notification handling ─────────────────────────────────

        private fun handleNotification(
            webSocket: WebSocket,
            json: String,
        ) {
            try {
                val payload = JSONObject(json)

                // ACK
                val ack =
                    JSONObject().apply {
                        put("id", payload.getInt("id"))
                        put("status", 200)
                        put("headers", JSONObject())
                        put("body", "")
                    }
                webSocket.send("3:::$ack")

                // Presence notification
                val url = payload.optString("url", "")
                if ("unifiedPresenceService" in url) {
                    handlePresenceNotification(payload.optString("body", ""))
                    return
                }

                if (callInbox.callback(url, payload)) return
                val body = JSONObject(payload.optString("body", "{}"))
                if (callInbox.incoming(body)) return
                val resourceType = body.optString("resourceType", "")
                val resource = body.optJSONObject("resource") ?: return
                val messageType = resource.optString("messagetype", "")

                val convLink = resource.optString("conversationLink", "")
                val chatId = URLDecoder.decode(convLink.substringAfterLast("/"), "UTF-8")
                if (chatId.isEmpty()) return

                when {
                    messageType == "ThreadActivity/MemberConsumptionHorizonUpdate" -> {
                        _events.tryEmit(Event.ReadHorizonUpdate(chatId, parseReadEvent(resource.optString("content", ""))))
                    }
                    messageType == "Control/Typing" -> {
                        // Teams sends typing with an empty imdisplayname, so never gate on the name.
                        val sender = resource.optString("imdisplayname", "")
                        _events.tryEmit(Event.Typing(chatId, sender))
                    }
                    resourceType == "NewMessage" && messageType in SHOWN_MESSAGE_TYPES -> {
                        // Same reading as in the chat, so an app card shows its text and not Teams' placeholder.
                        val preview = HtmlParser.parseMessage(with(api) { resource.contentHtml() }).text.take(200)
                        val senderMri = resource.optString("from", "").substringAfterLast("/")
                        _events.tryEmit(
                            Event.NewMessage(
                                chatId = chatId,
                                messageId = resource.optString("id", ""),
                                senderName = resource.optString("imdisplayname", ""),
                                previewText = preview,
                                senderMri = senderMri,
                                isUpdate = false,
                            ),
                        )
                    }
                    resourceType == "MessageUpdate" -> {
                        _events.tryEmit(
                            Event.NewMessage(
                                chatId = chatId,
                                messageId = resource.optString("id", ""),
                                senderName = "",
                                isUpdate = true,
                            ),
                        )
                    }
                    else -> Log.d(TAG, "Unhandled notification: resourceType=$resourceType body=${body.toString().take(500)}")
                }
            } catch (_: Exception) {
            }
        }

        private fun handlePresenceNotification(bodyStr: String) {
            try {
                val body = JSONObject(bodyStr)
                val presenceArr = body.optJSONArray("presence") ?: return
                for (i in 0 until presenceArr.length()) {
                    val item = presenceArr.getJSONObject(i)
                    val mri = item.optString("mri", "")
                    val userId = mri.mriToObjectId()
                    val presence = item.optJSONObject("presence") ?: continue
                    val availability = presence.optString("availability", "")
                    if (userId.isNotEmpty() && availability.isNotEmpty()) {
                        _events.tryEmit(Event.PresenceChanged(userId, availability))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Presence parse error", e)
            }
        }

        // ─── Presence subscription ────────────────────────────────

        suspend fun subscribePresence(userIds: List<String>) {
            val surl = trouterSurl ?: return
            if (userIds.isEmpty()) return
            try {
                api.subscribePresence(epid, "$surl/unifiedPresenceService", userIds)
                Log.d(TAG, "Subscribed presence for ${userIds.size} users")
            } catch (e: Exception) {
                Log.e(TAG, "Presence subscription failed", e)
            }
        }

        // ─── Registrar ─────────────────────────────────────────────

        private suspend fun register(surl: String) =
            withContext(Dispatchers.IO) {
                val token = api.getIc3Token()
                val body =
                    JSONObject().apply {
                        put(
                            "clientDescription",
                            JSONObject().apply {
                                put("appId", "TeamsCDLWebWorker")
                                put("aesKey", "")
                                put("languageId", "en-US")
                                put("platform", "chrome")
                                put("templateKey", "TeamsCDLWebWorker_2.6")
                                put("platformUIVersion", "1415/26022704215")
                            },
                        )
                        put("registrationId", epid)
                        put("nodeId", "")
                        put(
                            "transports",
                            JSONObject().apply {
                                put(
                                    "TROUTER",
                                    JSONArray().put(
                                        JSONObject().apply {
                                            put("context", "")
                                            put("path", surl)
                                            put("ttl", 3600)
                                        },
                                    ),
                                )
                            },
                        )
                    }

                val request =
                    Request
                        .Builder()
                        .url("https://teams.cloud.microsoft/registrar/prod/V2/registrations")
                        .post(body.toString().toRequestBody("application/json".toMediaType()))
                        .header("Authorization", "Bearer $token")
                        .header("X-MS-Migration", "True")
                        .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw Exception("Registrar ${response.code}")
                    }
                }
            }
    }
