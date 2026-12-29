package com.squads.app.calling.signaling

import com.squads.app.calling.CallHost
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.webrtc.PeerConnection
import javax.inject.Inject
import javax.inject.Singleton

data class RelayGrant(
    val username: String,
    val password: String,
    val expiresAtMs: Long,
    val relayHost: String = DEFAULT_RELAY_HOST,
) {
    fun toIceServers(): List<PeerConnection.IceServer> =
        listOf(
            PeerConnection.IceServer
                .builder(
                    listOf(
                        "turn:$relayHost:3478?transport=udp",
                        "turn:$relayHost:443?transport=tcp",
                        "turns:$relayHost:443",
                    ),
                ).setUsername(username)
                .setPassword(password)
                .createIceServer(),
        )

    companion object {
        const val DEFAULT_RELAY_HOST = "gateway-world.az.relay.teams.cloud.microsoft"
    }
}

/**
 * Fetches and caches Microsoft Teams TURN media relay credentials from `teams.microsoft.com/trap/tokens`.
 */
@Singleton
class TeamsRelayClient
    @Inject
    constructor(
        private val api: CallHost,
    ) {
        private val mutex = Mutex()
        private var cached: RelayGrant? = null

        suspend fun getRelayGrant(): RelayGrant =
            mutex.withLock {
                val now = System.currentTimeMillis()
                val existing = cached
                if (existing != null && existing.expiresAtMs - now > REFRESH_MARGIN_MS) {
                    return@withLock existing
                }
                val token = api.getIc3Token()
                val raw =
                    api.httpGet(
                        url = TOKENS_URL,
                        token = token,
                        headers =
                            mapOf(
                                "api-version" to "2",
                                "X-MS-Migration" to "True",
                                "Accept" to "application/json, text/javascript",
                            ),
                    )
                val json = JSONObject(raw)
                val first =
                    json.optJSONArray("tokens")?.optJSONObject(0)
                        ?: throw IllegalStateException("trap/tokens returned no relay token")
                val expiresSec = json.optLong("expires", 3600L).coerceAtLeast(300L)
                val grant =
                    RelayGrant(
                        username = first.getString("username"),
                        password = first.getString("password"),
                        expiresAtMs = now + expiresSec * 1000L,
                    )
                cached = grant
                grant
            }

        fun clearCache() {
            cached = null
        }

        private companion object {
            const val TOKENS_URL = "https://teams.microsoft.com/trap/tokens"
            const val REFRESH_MARGIN_MS = 5 * 60 * 1000L
        }
    }
