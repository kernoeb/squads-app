package com.squads.app.data

import android.net.Uri
import android.util.Log
import com.squads.app.auth.AuthManager
import com.squads.app.auth.OAuthConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

/** Extends CancellationException so in-flight coroutines cancel silently instead of crashing. */
class SessionExpiredException : CancellationException("Session expired — please log in again")

private const val SCOPE_GRAPH = "https://graph.microsoft.com/.default"
private const val SCOPE_CHATSVCAGG = "https://chatsvcagg.teams.microsoft.com/.default"
private const val SCOPE_IC3 = "https://ic3.teams.office.com/.default"
private const val SCOPE_PRESENCE = "https://presence.teams.microsoft.com/.default"
private const val SCOPE_SUBSTRATE = "https://substrate.office.com/.default"
private const val SCOPE_SPACES = "https://api.spaces.skype.com/.default"
private val FRACTIONAL_SECONDS_REGEX = Regex("(\\.\\d{3})\\d+")

const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64; rv:131.0) Gecko/20100101 Firefox/131.0"

private const val MAX_MISSING_PREVIEWS = 20

@Singleton
class TeamsApiClient
    @Inject
    constructor(
        private val authManager: AuthManager,
        private val emojiManager: EmojiManager,
        private val httpClient: OkHttpClient,
        internal val mockRepository: MockRepository,
        private val regionConfig: RegionConfig,
    ) {
        companion object {
            private const val TAG = "TeamsApiClient"
            private val CHATSVC_CONTACT_REGEX =
                Regex("^https://teams\\.microsoft\\.com/api/chatsvc/\\w+/v1/users/ME/contacts/")
        }

        internal val isDemoMode: Boolean
            get() = authManager.isDemoMode
        private val tokenCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
        private val tokenMutex = Mutex()
        private val userNameCache = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val missingPreviewCache = java.util.concurrent.ConcurrentHashMap<String, String>()

        private val _myUserId = MutableStateFlow<String?>(null)
        val myUserId: StateFlow<String?> = _myUserId

        private val _homeUserId = MutableStateFlow<String?>(null)
        val homeUserId: StateFlow<String?> = _homeUserId

        private val _guestTenantRevoked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val guestTenantRevoked: SharedFlow<Unit> = _guestTenantRevoked

        private var cachedUserDetails: Pair<List<ChatConversation>, List<Team>>? = null
        private var cacheTimestamp = 0L
        private val botIconCache = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val resolvedBotGroups = mutableSetOf<String>()

        // ─── Token management ────────────────────────────────────────

        private suspend fun getToken(
            scope: String,
            tenantOverride: String? = authManager.activeTenantId.value,
        ): String =
            tokenMutex.withLock {
                if (!active) throw SessionExpiredException()

                val cacheKey = if (tenantOverride != null) "$tenantOverride|$scope" else scope
                val cached = tokenCache[cacheKey]
                val now = System.currentTimeMillis() / 1000
                if (cached != null && cached.second > now + 60) {
                    return@withLock cached.first
                }

                val refreshToken =
                    authManager.getRefreshToken()
                        ?: throw Exception("Not authenticated")

                refreshAccessToken(refreshToken, scope, tenantOverride, cacheKey)
            }

        private suspend fun refreshAccessToken(
            refreshToken: String,
            scope: String,
            tenantId: String? = null,
            cacheKey: String = scope,
        ): String {
            val body =
                buildString {
                    append("client_id=${OAuthConfig.CLIENT_ID}")
                    append("&scope=${Uri.encode("$scope openid profile offline_access")}")
                    append("&grant_type=refresh_token")
                    append("&client_info=1")
                    append("&x-client-SKU=msal.js.browser")
                    append("&x-client-VER=3.7.1")
                    append("&refresh_token=$refreshToken")
                    append("&claims=${Uri.encode("{\"access_token\":{\"xms_cc\":{\"values\":[\"CP1\"]}}}")}")
                }

            val json =
                try {
                    httpPost(
                        url = OAuthConfig.tokenV2Url(tenantId),
                        body = body,
                        contentType = "application/x-www-form-urlencoded",
                        headers = mapOf("Origin" to "https://teams.microsoft.com"),
                    )
                } catch (e: Exception) {
                    // Typed check first; message fallback covers a body the parser could not read.
                    val invalidGrant =
                        (e as? HttpException)?.errorCode == "invalid_grant" ||
                            e.message?.contains("invalid_grant") == true
                    // If a secondary/guest organization refuses the refresh token, verify the home session
                    // before deciding whether to fall back to the home org or sign out.
                    if (tenantId != null && invalidGrant) {
                        refreshAccessToken(refreshToken, SCOPE_GRAPH, null, SCOPE_GRAPH)
                        if (tenantId == authManager.activeTenantId.value) {
                            _guestTenantRevoked.tryEmit(Unit)
                        }
                        throw TenantAccessException("Organization access denied", e)
                    }
                    // The search service may refuse a sign-in that still works elsewhere. A Graph token
                    // tells the two apart: it signs the user out only if the sign-in is revoked.
                    if (invalidGrant && scope == SCOPE_SUBSTRATE) {
                        refreshAccessToken(refreshToken, SCOPE_GRAPH, null, SCOPE_GRAPH)
                        throw e
                    }
                    if (invalidGrant) {
                        Log.w(TAG, "Refresh token expired or revoked, logging out")
                        clearAll()
                        authManager.logout()
                        throw SessionExpiredException()
                    }
                    throw e
                }

            val accessToken = json.getString("access_token")
            val expiresIn = json.optLong("expires_in", 3600)
            tokenCache[cacheKey] = accessToken to (System.currentTimeMillis() / 1000 + expiresIn)
            if (tenantId == null) {
                extractTenantIdFromJwt(accessToken)?.let { authManager.setHomeTenantId(it) }
            }
            if (active && tenantId == authManager.activeTenantId.value) {
                ensureTenantId(accessToken)
            }
            return accessToken
        }

        /** Lists all organizations (home + guest tenants) this account belongs to. */
        suspend fun listTenants(): List<TeamsTenant> {
            if (isDemoMode) {
                return listOf(
                    TeamsTenant(id = "demo-home", name = "Contoso (Home)", isGuest = false),
                    TeamsTenant(id = "demo-guest", name = "Fabrikam Partner", isGuest = true),
                )
            }
            val homeSpacesToken = getToken(SCOPE_SPACES, tenantOverride = null)
            val mtRegion = regionConfig.homeRegion ?: regionConfig.region ?: RegionConfig.DEFAULT
            val url = "https://teams.cloud.microsoft/api/mt/$mtRegion/beta/users/tenants"
            val raw = httpGet(url, homeSpacesToken)
            return TenantParser.parseTenants(raw)
        }

        /** Verifies that a refresh-token exchange succeeds for [tenantId] before wiping local caches. */
        suspend fun verifyTenantAccess(tenantId: String?) {
            if (isDemoMode) return
            getToken(SCOPE_CHATSVCAGG, tenantOverride = tenantId)
        }

        // ─── HTTP helpers ────────────────────────────────────────────

        internal suspend fun httpGet(
            url: String,
            token: String,
            headers: Map<String, String> = emptyMap(),
        ): String =
            withContext(Dispatchers.IO) {
                val builder =
                    Request
                        .Builder()
                        .url(url)
                        .header("Authorization", "Bearer $token")
                        .header("User-Agent", USER_AGENT)
                headers.forEach { (k, v) -> builder.header(k, v) }
                httpClient.newCall(builder.build()).execute().use { response ->
                    val body = response.body.string()
                    if (!response.isSuccessful) {
                        throw HttpException.fromResponse(response.code, body)
                    }
                    body
                }
            }

        internal suspend fun httpPostRaw(
            url: String,
            body: String,
            contentType: String,
            headers: Map<String, String> = emptyMap(),
            token: String? = null,
            method: String = "POST",
        ): String =
            withContext(Dispatchers.IO) {
                val requestBody = body.toRequestBody(contentType.toMediaType())
                val builder =
                    Request
                        .Builder()
                        .url(url)
                        .method(method, requestBody)
                        .header("User-Agent", USER_AGENT)
                token?.let { builder.header("Authorization", "Bearer $it") }
                headers.forEach { (k, v) -> builder.header(k, v) }

                httpClient.newCall(builder.build()).execute().use { response ->
                    val responseBody = response.body.string()
                    if (!response.isSuccessful) {
                        throw HttpException.fromResponse(response.code, responseBody)
                    }
                    responseBody
                }
            }

        internal suspend fun httpPost(
            url: String,
            body: String,
            contentType: String,
            headers: Map<String, String> = emptyMap(),
            token: String? = null,
        ): JSONObject = JSONObject(httpPostRaw(url, body, contentType, headers, token))

        internal suspend fun authenticatedGet(
            url: String,
            scope: String,
            headers: Map<String, String> = emptyMap(),
            tenantOverride: String? = authManager.activeTenantId.value,
        ): String {
            val token = getToken(scope, tenantOverride)
            return httpGet(url, token, headers)
        }

        /**
         * Graph calls (mail, calendar, calendar sync, profile) stay pinned to the home tenant,
         * since B2B guest accounts typically have no mailbox or calendar in external organizations.
         */
        internal suspend fun graphGet(
            path: String,
            headers: Map<String, String> = emptyMap(),
        ) = authenticatedGet(path, SCOPE_GRAPH, headers, tenantOverride = null)

        internal suspend fun getHomeGraphToken(): String? = if (isDemoMode) null else getToken(SCOPE_GRAPH, tenantOverride = null)

        internal suspend fun graphPost(
            url: String,
            bodyJson: String = "",
            headers: Map<String, String> = emptyMap(),
        ): String {
            val token = getToken(SCOPE_GRAPH, tenantOverride = null)
            return httpPostRaw(
                url = url,
                body = bodyJson,
                contentType = "application/json",
                headers = headers,
                token = token,
            )
        }

        internal suspend fun graphRequest(
            method: String,
            url: String,
            bodyJson: String? = null,
            destination: java.io.OutputStream? = null,
        ): Unit =
            withContext(Dispatchers.IO) {
                val token = getToken(SCOPE_GRAPH, tenantOverride = null)
                val builder =
                    Request
                        .Builder()
                        .url(url)
                        .method(method, bodyJson?.toRequestBody("application/json".toMediaType()))
                        .header("Authorization", "Bearer $token")
                        .header("User-Agent", USER_AGENT)
                httpClient.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw HttpException.fromResponse(response.code, response.peekBody(8192).string())
                    }
                    if (destination != null) response.body.byteStream().copyTo(destination)
                }
            }

        /** IC3 token for Trouter auth + registrar. */
        suspend fun getIc3Token(): String = getToken(SCOPE_IC3)

        internal suspend fun uploadAmsImage(
            createBody: String,
            bytes: ByteArray,
        ): Pair<String, String> =
            withContext(Dispatchers.IO) {
                discoverRegion()
                val base = "${regionConfig.amsBase()}/v1/objects"
                val token = getIc3Token()
                val version = "1415/1.0.0.2018090100"
                val created =
                    httpPost(
                        url = "$base/",
                        body = createBody,
                        contentType = "application/json",
                        headers = mapOf("x-ms-client-version" to version, "Accept" to "application/json"),
                        token = token,
                    )
                val id = created.getString("id").also { require(it.isNotBlank()) }
                val objectUrl = "$base/${Uri.encode(id)}"
                val request =
                    Request
                        .Builder()
                        .url("$objectUrl/content/imgpsh")
                        .put(bytes.toRequestBody("application/octet-stream".toMediaType()))
                        .header("Authorization", "Bearer $token")
                        .header("x-ms-client-version", version)
                        .header("Content-Range", "bytes 0-${bytes.lastIndex}/${bytes.size}")
                        .header("User-Agent", USER_AGENT)
                        .build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw HttpException.fromResponse(response.code, response.body.string())
                }
                id to "$objectUrl/views/imgpsh_fullsize"
            }

        /**
         * Resolves the current user's object ID for the active tenant without requiring UI startup
         * (used by background push to filter out own messages after boot or app update).
         */
        suspend fun resolveCurrentUserId(): String? {
            _myUserId.value?.takeIf { it.isNotBlank() }?.let { return it }
            if (isDemoMode) return null
            if (authManager.activeTenantId.value != null) {
                authManager.activeTenantUserId.value?.takeIf { it.isNotBlank() }?.let { id ->
                    _myUserId.value = id
                    return id
                }
            }
            val oid =
                runCatching { extractClaimFromJwt(getIc3Token(), "oid") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
            if (oid != null) _myUserId.value = oid
            return oid
        }

        /**
         * Token for [url], or null unless it is https on an allowlisted Microsoft host.
         * Used by the Coil auth interceptor, so [url] may be attacker-controlled.
         */
        suspend fun getTokenForUrl(url: String): String? =
            if (isDemoMode) {
                null
            } else {
                when (TokenScopeResolver.resolve(url)) {
                    TokenScope.GRAPH -> {
                        val homeId = _homeUserId.value
                        val isOwnHomePhoto = homeId != null && url.contains("/users/$homeId/", ignoreCase = true)
                        if (isOwnHomePhoto) getToken(SCOPE_GRAPH, tenantOverride = null) else getToken(SCOPE_GRAPH)
                    }
                    TokenScope.IC3 -> getToken(SCOPE_IC3)
                    null -> null
                }
            }

        // ─── User / profile ──────────────────────────────────────────

        suspend fun getMe(): UserProfile {
            if (isDemoMode) {
                val mock = mockRepository.getMe()
                _myUserId.value = mock.id
                _homeUserId.value = mock.id
                return mock
            }
            val json = JSONObject(graphGet("https://graph.microsoft.com/v1.0/me?\$select=id,displayName,mail,jobTitle"))
            val homeId = json.str("id")
            if (homeId.isNotEmpty()) _homeUserId.value = homeId
            val effectiveId =
                if (authManager.activeTenantId.value != null) {
                    authManager.activeTenantUserId.value
                        ?: extractClaimFromJwt(getToken(SCOPE_CHATSVCAGG), "oid")
                        ?: homeId
                } else {
                    homeId
                }
            _myUserId.value = effectiveId
            return UserProfile(
                id = effectiveId,
                displayName = json.str("displayName", "User"),
                email = json.str("mail"),
                jobTitle = json.str("jobTitle").ifEmpty { null },
            )
        }

        // ─── Presence ────────────────────────────────────────────────

        suspend fun getPresences(userIds: List<String>): Map<String, PresenceAvailability> {
            if (isDemoMode) return mockRepository.getPresences(userIds)
            if (userIds.isEmpty()) return emptyMap()
            return try {
                val token = getToken(SCOPE_PRESENCE)
                val body = JSONArray(userIds.take(650).map { JSONObject().put("mri", "8:orgid:$it") })
                val raw =
                    httpPostRaw(
                        url = "https://presence.teams.microsoft.com/v1/presence/getpresence/",
                        body = body.toString(),
                        contentType = "application/json",
                        token = token,
                    )
                val result = mutableMapOf<String, PresenceAvailability>()
                for (item in JSONArray(raw).objects()) {
                    val userId = item.str("mri").mriToObjectId()
                    val presence = item.optJSONObject("presence")
                    if (presence != null) {
                        result[userId] = PresenceAvailability.fromString(presence.str("availability", "Offline"))
                    }
                }
                result
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch presences", e)
                emptyMap()
            }
        }

        /** How far each member of a chat has read. No list endpoint carries it for anyone but you. */
        suspend fun getReadMarkers(chatId: String): List<ReadMarker> {
            if (isDemoMode) return mockRepository.getReadMarkers(chatId)
            return parseReadMarkers(authenticatedGet("${regionConfig.chatsvcThreadsBase()}/$chatId/consumptionhorizons", SCOPE_IC3))
        }

        // ─── Mark as read ────────────────────────────────────────────

        suspend fun markChatAsRead(
            chatId: String,
            lastMessageId: String? = null,
        ) {
            if (isDemoMode) return
            try {
                val token = getToken(SCOPE_IC3)
                val now = System.currentTimeMillis()
                val horizon = "$now;0;${lastMessageId ?: now}"
                val base = "${regionConfig.chatsvcBase()}/conversations"
                httpPut(
                    url = "$base/$chatId/properties?name=consumptionhorizon",
                    body = JSONObject().put("consumptionhorizon", horizon).toString(),
                    contentType = "application/json",
                    token = token,
                )
                invalidateCache()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to mark chat as read: $chatId", e)
            }
        }

        suspend fun subscribePresence(
            endpointId: String,
            trouterUri: String,
            userIds: List<String>,
        ) {
            val token = getToken(SCOPE_PRESENCE)
            val body =
                JSONObject().apply {
                    put("trouterUri", trouterUri)
                    put("shouldPurgePreviousSubscriptions", true)
                    put(
                        "subscriptionsToAdd",
                        JSONArray(
                            userIds.map {
                                JSONObject().put("mri", "8:orgid:$it").put("source", "ups")
                            },
                        ),
                    )
                    put("subscriptionsToRemove", JSONArray())
                }
            httpPostRaw(
                url = regionConfig.upsSubscriptionUrl(endpointId),
                body = body.toString(),
                contentType = "application/json",
                headers =
                    mapOf(
                        "x-ms-client-user-agent" to "Teams-V2-Web",
                        "x-ms-client-version" to "1415/26022704215",
                        "x-ms-client-type" to "cdlworker",
                        "x-ms-endpoint-id" to endpointId,
                        "x-ms-correlation-id" to UUID.randomUUID().toString(),
                    ),
                token = token,
            )
        }

        private suspend fun getMyUserId(): String {
            authManager.activeTenantUserId.value?.let {
                _myUserId.value = it
                return it
            }
            _myUserId.value?.let { return it }
            if (authManager.activeTenantId.value != null) {
                val oid = extractClaimFromJwt(getToken(SCOPE_CHATSVCAGG), "oid")
                if (!oid.isNullOrBlank()) {
                    _myUserId.value = oid
                    return oid
                }
            }
            return getMe().id.also { _myUserId.value = it }
        }

        private suspend fun resolveUserName(userId: String): String? {
            userNameCache[userId]?.let { return it }
            return try {
                val json = JSONObject(authenticatedGet("https://graph.microsoft.com/v1.0/users/$userId?\$select=displayName", SCOPE_GRAPH))
                json.str("displayName").ifEmpty { null }?.also { userNameCache[userId] = it }
            } catch (e: Exception) {
                Log.d(TAG, "Failed to resolve user name: $userId", e)
                null
            }
        }

        /**
         * Fallback for external/cross-tenant users: Graph `/users/{id}` fails (404)
         * because the objectId belongs to another tenant. Fetch a few messages from
         * the chat to extract `imdisplayname` for the unresolved user.
         */
        private suspend fun resolveViaMessages(
            rawChats: JSONArray,
            unresolved: Set<String>,
        ) {
            // Map each unresolved userId → chatId it belongs to
            val targets = mutableListOf<Pair<String, String>>() // chatId to userId
            for (chat in rawChats.objects()) {
                if (chat.optBoolean("isConversationDeleted", false)) continue
                val members = chat.optJSONArray("members") ?: continue
                for (m in members.objects()) {
                    val objId = m.str("objectId")
                    if (objId in unresolved && !targets.any { it.second == objId }) {
                        targets += chat.optString("id") to objId
                    }
                }
            }
            coroutineScope {
                targets
                    .take(10)
                    .map { (chatId, userId) ->
                        async {
                            try {
                                val url =
                                    "${regionConfig.chatsvcBase()}/conversations/$chatId/messages?pageSize=20"
                                val json = JSONObject(authenticatedGet(url, SCOPE_IC3))
                                val messages = json.optJSONArray("messages") ?: return@async
                                for (msg in messages.objects()) {
                                    val from = msg.optString("from", "")
                                    if (userId in from) {
                                        val name = msg.str("imdisplayname")
                                        if (name.isNotEmpty()) {
                                            userNameCache.putIfAbsent(userId, name)
                                            return@async
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                Log.d(TAG, "Failed to resolve user via messages", e)
                            }
                        }
                    }.awaitAll()
            }
        }

        // ─── User details (chats + teams) ────────────────────────────

        private suspend fun discoverRegion() {
            if (regionConfig.isResolved) return
            val tenantAtStart = authManager.activeTenantId.value
            try {
                val token = getToken(SCOPE_CHATSVCAGG, tenantOverride = tenantAtStart)
                val noRedirectClient = httpClient.newBuilder().followRedirects(false).build()
                val request =
                    Request
                        .Builder()
                        .url("https://teams.microsoft.com/api/csa/api/v2/teams/users/me")
                        .header("Authorization", "Bearer $token")
                        .header("User-Agent", USER_AGENT)
                        .build()
                withContext(Dispatchers.IO) {
                    noRedirectClient.newCall(request).execute().use { response ->
                        if (!active || authManager.activeTenantId.value != tenantAtStart) {
                            throw SessionExpiredException()
                        }
                        val location = response.header("Location")
                        if (response.isRedirect && location != null) {
                            RegionConfig.extractRegionFromUrl(location)?.let { resolved ->
                                regionConfig.setRegion(resolved)
                                if (tenantAtStart == null) regionConfig.setHomeRegion(resolved)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SessionExpiredException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Region discovery failed", e)
            }
            if (active && authManager.activeTenantId.value == tenantAtStart && !regionConfig.isResolved) {
                regionConfig.setRegion(RegionConfig.DEFAULT)
                if (tenantAtStart == null) regionConfig.setHomeRegion(RegionConfig.DEFAULT)
            }
        }

        /**
         * Fetch user details (teams + chats). Cached for 30s
         * so ChatsViewModel and TeamsViewModel don't duplicate the call.
         */
        suspend fun getUserDetails(): Pair<List<ChatConversation>, List<Team>> {
            if (isDemoMode) return mockRepository.getChats() to mockRepository.getTeams()
            val now = System.currentTimeMillis()
            cachedUserDetails?.let { if (now - cacheTimestamp < 30_000) return it }

            discoverRegion()

            val body =
                authenticatedGet(
                    "${regionConfig.csaBase()}/users/me",
                    SCOPE_CHATSVCAGG,
                )
            val json = JSONObject(body)

            val rawChats = json.optJSONArray("chats") ?: JSONArray()
            val teams = parseTeamList(json.optJSONArray("teams") ?: JSONArray())
            val myUserId =
                try {
                    getMyUserId()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to get user ID during getUserDetails", e)
                    ""
                }

            val chats =
                coroutineScope {
                    val notes = async { notesChat(myUserId) }

                    // Resolve unknown member names in parallel (up to 30)
                    val idsToResolve = collectUnresolvedMemberIds(rawChats, myUserId)
                    if (idsToResolve.isNotEmpty()) {
                        idsToResolve.take(30).map { async { resolveUserName(it) } }.awaitAll()
                    }

                    // Fallback: resolve remaining via chat messages (cross-tenant users)
                    val stillUnresolved = idsToResolve.filterTo(mutableSetOf()) { !userNameCache.containsKey(it) }
                    if (stillUnresolved.isNotEmpty()) {
                        resolveViaMessages(rawChats, stillUnresolved)
                    }

                    val parsed = parseChatList(rawChats, myUserId).withMissingPreviews(rawChats)
                    // Prefer Notes as Teams lists it, if it ever does: that copy has the unread state.
                    val listedNotes = parsed.firstOrNull { it.id == NOTES_CHAT_ID }
                    listOf(listedNotes ?: notes.await()) + parsed.filter { it.id != NOTES_CHAT_ID }
                }
            return (chats to teams).also {
                cachedUserDetails = it
                cacheTimestamp = now
            }
        }

        fun invalidateCache() {
            cachedUserDetails = null
            cacheTimestamp = 0L
        }

        @Volatile
        private var active = true

        /**
         * Blocks in-flight polls and clears tenant-scoped caches before wiping Room on org switch.
         * Call [activate] once the new tenant is set.
         */
        fun clearForTenantSwitch() {
            active = false
            tokenCache.clear()
            userNameCache.clear()
            missingPreviewCache.clear()
            botIconCache.clear()
            resolvedBotGroups.clear()
            cachedTenantId = null
            _myUserId.value = null
            regionConfig.clearActiveRegion()
            invalidateCache()
            HtmlParser.clearCache()
        }

        fun clearAll() {
            active = false
            tokenCache.clear()
            userNameCache.clear()
            missingPreviewCache.clear()
            botIconCache.clear()
            resolvedBotGroups.clear()
            cachedTenantId = null
            _myUserId.value = null
            _homeUserId.value = null
            regionConfig.clear()
            invalidateCache()
            HtmlParser.clearCache()
        }

        fun activate() {
            active = true
        }

        private fun collectUnresolvedMemberIds(
            rawChats: JSONArray,
            myUserId: String,
        ): Set<String> {
            val ids = mutableSetOf<String>()
            for (chat in rawChats.objects()) {
                if (chat.optBoolean("isConversationDeleted", false)) continue
                val title = chat.str("title")
                val needsResolution =
                    title.isEmpty() ||
                        title == "Direct Chat" ||
                        title == "Group Chat" ||
                        title.startsWith("Group (")
                if (!needsResolution) continue

                for (member in (chat.optJSONArray("members") ?: JSONArray()).objects()) {
                    val objId = member.str("objectId")
                    if (objId.isNotEmpty() && objId != myUserId && !userNameCache.containsKey(objId)) {
                        ids += objId
                    }
                }
            }
            return ids
        }

        // users/me never lists your own Notes chat: Teams keeps it apart, under a fixed id.
        // Every chat call works with that id, so only the row has to be built here.
        private suspend fun notesChat(myUserId: String): ChatConversation {
            val last =
                try {
                    lastShownMessage(NOTES_CHAT_ID)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed to load the latest note", e)
                    null
                }
            return ChatConversation(
                id = NOTES_CHAT_ID,
                title = "Notes",
                lastMessage = last?.listPreview().orEmpty(),
                lastMessageTime = last?.timestamp ?: LocalDateTime.now(),
                isOneOnOne = true,
                memberCount = 1,
                memberId = myUserId.ifEmpty { null },
            )
        }

        // Deleted messages still count in a page, so a few deletions in a row can fill the first one.
        private suspend fun lastShownMessage(chatId: String): ChatMessage? =
            getChatMessages(chatId, pageSize = 5).lastOrNull()
                ?: getChatMessages(chatId, pageSize = 50).lastOrNull()

        // users/me gives an empty text for a deleted message and for a file sent alone, with nothing to
        // tell them apart. Only the messages of the chat can, read once per version of its last message.
        private suspend fun List<ChatConversation>.withMissingPreviews(rawChats: JSONArray): List<ChatConversation> {
            val versions =
                rawChats.objects().associate { c ->
                    val last = c.optJSONObject("lastMessage")
                    c.optString("id") to "${last?.str("id")}/${last?.str("version")}"
                }
            val previews =
                coroutineScope {
                    filter { it.lastMessage.isBlank() }
                        .take(MAX_MISSING_PREVIEWS)
                        .map { chat -> async { chat.id to missingPreview(chat.id, "${chat.id}/${versions[chat.id]}") } }
                        .awaitAll()
                        .toMap()
                }
            return map { chat -> previews[chat.id]?.let { chat.copy(lastMessage = it) } ?: chat }
        }

        private suspend fun missingPreview(
            chatId: String,
            cacheKey: String,
        ): String =
            missingPreviewCache[cacheKey]
                ?: try {
                    lastShownMessage(chatId)?.listPreview().orEmpty().also { missingPreviewCache[cacheKey] = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load a chat preview: ${(e as? HttpException)?.summary ?: e.javaClass.simpleName}")
                    // Teams refuses the messages of a chat you have left: asking again would not help.
                    if ((e as? HttpException)?.code == 403) missingPreviewCache[cacheKey] = ""
                    ""
                }

        // ─── Chat parsing ────────────────────────────────────────────

        private fun parseChatList(
            arr: JSONArray,
            myUserId: String,
        ): List<ChatConversation> =
            arr
                .objects()
                .filter { !it.optBoolean("isConversationDeleted", false) }
                .map { c ->
                    val members = c.optJSONArray("members") ?: JSONArray()
                    val isOneOnOne = c.optBoolean("isOneOnOne", false)
                    val lastMsg = c.optJSONObject("lastMessage")
                    val otherMemberIds =
                        if (!isOneOnOne) {
                            findOtherMemberIds(members, myUserId, 2)
                        } else {
                            emptyList()
                        }

                    ChatConversation(
                        id = c.optString("id"),
                        title = getChatDisplayName(c, members, myUserId),
                        lastMessage = lastMsg?.let { formatLastMessage(it) } ?: "",
                        lastMessageTime = parseLastMessageTime(c, lastMsg),
                        isOneOnOne = isOneOnOne,
                        isUnread = !c.optBoolean("isRead", true),
                        memberCount = members.length(),
                        memberId = if (isOneOnOne) findOtherMemberId(members, myUserId) else null,
                        memberIds = otherMemberIds,
                        memberNames = otherMemberIds.map { userNameCache[it] ?: "?" },
                    )
                }.sortedByDescending { it.lastMessageTime }

        private fun formatLastMessage(msg: JSONObject): String {
            val parsed = HtmlParser.parseMessage(msg.contentHtml())
            if (parsed.text.isNotBlank()) return parsed.text
            if (parsed.imageUrls.isNotEmpty()) return "Sent a photo"
            return ""
        }

        private fun parseLastMessageTime(
            chat: JSONObject,
            lastMsg: JSONObject?,
        ): LocalDateTime {
            if (lastMsg != null) {
                val ts =
                    lastMsg
                        .str("composeTime")
                        .ifEmpty { lastMsg.str("composetime") }
                        .ifEmpty { lastMsg.str("originalArrivalTime") }
                        .ifEmpty { lastMsg.str("originalarrivaltime") }
                return parseTimestamp(ts)
            }
            return parseTimestamp(chat.str("lastJoinAt").ifEmpty { chat.str("createdAt") })
        }

        private fun findOtherMemberIds(
            members: JSONArray,
            myUserId: String,
            limit: Int,
        ): List<String> =
            members
                .objects()
                .map { it.str("objectId") }
                .filter { it.isNotEmpty() && it != myUserId }
                .take(limit)

        private fun findOtherMemberId(
            members: JSONArray,
            myUserId: String,
        ): String? = findOtherMemberIds(members, myUserId, 1).firstOrNull()

        private fun getChatDisplayName(
            chat: JSONObject,
            members: JSONArray,
            myUserId: String,
        ): String {
            val rawTitle = chat.str("title")
            if (rawTitle.isNotEmpty() &&
                rawTitle != "Direct Chat" &&
                rawTitle != "Group Chat" &&
                !rawTitle.startsWith("Group (")
            ) {
                return rawTitle
            }

            val memberNames =
                members
                    .objects()
                    .filter { it.str("objectId").let { id -> id.isNotEmpty() && id != myUserId } }
                    .mapNotNull { m ->
                        userNameCache[m.str("objectId")]
                            ?: m.str("displayName").ifEmpty { null }
                    }

            if (memberNames.isNotEmpty()) {
                return when {
                    memberNames.size <= 3 -> memberNames.joinToString(" & ")
                    else -> "${memberNames[0]} & ${memberNames[1]} +${memberNames.size - 2}"
                }
            }

            val lastMsg = chat.optJSONObject("lastMessage")
            if (lastMsg != null && !chat.optBoolean("isLastMessageFromMe", false)) {
                val senderName = lastMsg.str("imDisplayName")
                if (senderName.isNotEmpty()) return senderName
            }

            return if (chat.optBoolean("isOneOnOne", false)) {
                "1:1 Chat"
            } else {
                "Group (${members.length()} members)"
            }
        }

        // ─── Chat messages ───────────────────────────────────────────

        suspend fun getChatMessages(
            threadId: String,
            pageSize: Int = 200,
        ): List<ChatMessage> = getChatMessagesPage(threadId, pageSize).messages

        /** The newest messages of a chat, with the link to older ones. */
        suspend fun getChatMessagesPage(
            threadId: String,
            pageSize: Int = 200,
        ): ChatMessagePage {
            if (isDemoMode) return ChatMessagePage(mockRepository.getMessages(threadId), olderPageUrl = null)
            return fetchChatMessagesPage(threadId, "${chatMessagesUrl(threadId)}?pageSize=$pageSize")
        }

        /** The page behind [ChatMessagePage.olderPageUrl]. */
        suspend fun getOlderChatMessages(
            threadId: String,
            olderPageUrl: String,
        ): ChatMessagePage {
            if (isDemoMode) return ChatMessagePage(emptyList(), olderPageUrl = null)
            require(olderPageUrl.startsWith(chatMessagesUrl(threadId))) { "Older page link leaves the chat service" }
            return fetchChatMessagesPage(threadId, olderPageUrl)
        }

        private fun chatMessagesUrl(threadId: String) = "${regionConfig.chatsvcBase()}/conversations/$threadId/messages"

        private suspend fun fetchChatMessagesPage(
            threadId: String,
            url: String,
        ): ChatMessagePage {
            val body = authenticatedGet(url, SCOPE_IC3)
            val myUserId =
                try {
                    getMyUserId()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to get user ID during getChatMessages", e)
                    ""
                }
            // Parsing a page of messages with Jsoup on the main thread makes the chat stutter.
            val messages = withContext(Dispatchers.Default) { parseChatMessages(body, myUserId) }
            return ChatMessagePage(messages, parseOlderPageUrl(body, chatMessagesUrl(threadId)))
        }

        private fun parseChatMessages(
            body: String,
            myUserId: String,
        ): List<ChatMessage> {
            val messages = JSONObject(body).optJSONArray("messages") ?: return emptyList()
            return messages
                .objects()
                .filter { it.str("messagetype") in SHOWN_MESSAGE_TYPES }
                .mapNotNull { m ->
                    val props = m.optJSONObject("properties")
                    if (ChatMessageComposer.isDeleted(props)) return@mapNotNull null
                    val rawHtml = m.contentHtml()
                    val parsed = HtmlParser.parseMessage(rawHtml)
                    val fileImageUrls = parseFileAttachmentImages(props)
                    val fileHtml = ChatMessageComposer.parseNonImageFiles(props, rawHtml)
                    val allImageUrls = parsed.imageUrls + fileImageUrls
                    if (parsed.text.isBlank() && fileHtml.isEmpty() && allImageUrls.isEmpty()) return@mapNotNull null

                    val senderMri = stripSenderUrl(m.str("from"))
                    val senderObjId = senderMri.mriToObjectId()

                    ChatMessage(
                        id = m.optString("id", ""),
                        content = parsed.text,
                        contentHtml = rawHtml,
                        fileNoticesHtml = fileHtml,
                        senderName = m.str("imdisplayname", "Unknown"),
                        senderId = senderMri,
                        senderObjectId = senderObjId,
                        timestamp = parseTimestamp(m.str("composetime").ifEmpty { m.str("originalarrivaltime") }),
                        isFromMe = senderObjId == myUserId,
                        reactions = parseReactions(m.optJSONObject("properties")?.optJSONArray("emotions"), myUserId),
                        imageUrls = allImageUrls,
                        replyToName = parsed.replyToName,
                        replyToPreview = parsed.replyToPreview,
                        clientMessageId = m.str("clientmessageid"),
                        isEdited =
                            m
                                .optJSONObject("properties")
                                ?.str("edittime")
                                .orEmpty()
                                .let { it.isNotBlank() && it != "0" },
                    )
                }.sortedBy { it.timestamp }
                // Parse each bubble now, on this background thread, so opening the chat does not.
                .onEach { HtmlParser.messageBlocks(it.contentHtml, it.content, it.imageUrls) }
        }

        private fun stripSenderUrl(url: String): String =
            url
                .replace(CHATSVC_CONTACT_REGEX, "")
                .removePrefix("https://notifications.skype.net/v1/users/ME/contacts/")

        /**
         * Chat messages whose text matches [query], from the search service behind the Teams search box.
         * The Graph search cannot be used: the Graph token of this sign-in has no chat permission.
         */
        suspend fun searchChatMessages(query: String): List<MessageSearchHit> {
            if (isDemoMode) return mockRepository.searchMessages(query)
            val body = messageSearchRequestBody(query) ?: return emptyList()
            val response = httpPostRaw(SUBSTRATE_SEARCH_URL, body, "application/json", token = getToken(SCOPE_SUBSTRATE))
            return parseMessageSearchResponse(response)
        }

        // ─── Teams / channels ────────────────────────────────────────

        suspend fun getChannelMessages(
            teamId: String,
            channelId: String,
        ): List<ChannelMessage> {
            if (isDemoMode) return mockRepository.getChannelMessages(teamId, channelId)
            val url = "${regionConfig.csaBase()}/$teamId/channels/$channelId"
            val json = JSONObject(authenticatedGet(url, SCOPE_CHATSVCAGG))
            val chains = json.optJSONArray("replyChains") ?: return emptyList()

            val messages =
                chains.objects().mapNotNull { chain ->
                    val msgs = chain.optJSONArray("messages") ?: return@mapNotNull null
                    val allMessages = msgs.objects().sortedBy { it.optString("id", "0").toLongOrNull() ?: 0L }
                    val root =
                        parseChannelMessage(allMessages.firstOrNull() ?: return@mapNotNull null)
                            ?: return@mapNotNull null

                    val props = allMessages.first().optJSONObject("properties")
                    val subject =
                        if (props == null || props.isNull("subject")) "" else props.optString("subject", "")

                    val replies = allMessages.drop(1).mapNotNull { parseChannelMessage(it) }

                    root.copy(subject = subject, replies = replies)
                }

            return messages
        }

        suspend fun resolveAndApplyBotIcons(
            messages: List<ChannelMessage>,
            groupId: String,
        ): List<ChannelMessage> {
            if (groupId.isEmpty() || resolvedBotGroups.contains(groupId)) return messages.withBotIcons()
            val botIds =
                buildSet {
                    for (msg in messages) {
                        if (msg.isBot) add(msg.botAppId)
                        for (r in msg.replies) if (r.isBot) add(r.botAppId)
                    }
                }
            if (botIds.isEmpty()) return messages
            if (botIds.all { botIconCache.containsKey(it) }) return messages.withBotIcons()
            try {
                val response =
                    graphGet(
                        "https://graph.microsoft.com/beta/teams/$groupId/installedApps?\$expand=teamsAppDefinition(\$expand=bot,colorIcon)",
                    )
                val apps = JSONObject(response).optJSONArray("value") ?: return messages
                apps.objects().forEach { app ->
                    val def = app.optJSONObject("teamsAppDefinition") ?: return@forEach
                    val botId = def.optJSONObject("bot")?.optString("id", "") ?: ""
                    if (botId.isEmpty()) return@forEach
                    val webUrl = def.optJSONObject("colorIcon")?.optString("webUrl", "") ?: ""
                    if (webUrl.isNotEmpty()) {
                        botIconCache[botId] = webUrl
                    }
                }
                resolvedBotGroups.add(groupId)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to resolve bot icons", e)
            }
            return messages.withBotIcons()
        }

        private fun List<ChannelMessage>.withBotIcons(): List<ChannelMessage> =
            map { msg ->
                if (!msg.isBot && msg.replies.none { it.isBot }) {
                    msg
                } else {
                    msg.copy(
                        senderPhotoUrl = if (msg.isBot) botIconCache[msg.botAppId] else null,
                        replies =
                            msg.replies.map { r ->
                                if (r.isBot) r.copy(senderPhotoUrl = botIconCache[r.botAppId]) else r
                            },
                    )
                }
            }

        // Chat service payloads spell the key "messagetype", channel and chat-list ones "messageType".
        internal fun JSONObject.contentHtml(): String {
            val type = str("messageType").ifEmpty { str("messagetype") }
            // A card we cannot read still shows its fallback text, so its thread or preview is not lost.
            if (type == MEDIA_CARD_TYPE) CardHtml.fromMediaCard(str("content"))?.let { return it }
            val html = HtmlParser.messageHtml(str("content"), type)
            // Some apps send their card in a property and only a summary, or nothing, in the content.
            // The property may come as a JSON string or as an array, and str() reads both as text.
            val cards = optJSONObject("properties")?.str("cards").orEmpty()
            if (cards.isBlank()) return html
            return CardHtml.withCard(html, CardHtml.fromCardsProperty(cards))
        }

        private fun parseChannelMessage(m: JSONObject): ChannelMessage? {
            val content = HtmlParser.parseMessage(m.contentHtml()).text
            if (content.isBlank()) return null
            val sender = m.str("imdisplayname").ifEmpty { m.str("imDisplayName", "") }
            if (sender.isEmpty()) return null
            return ChannelMessage(
                id = m.optString("id", ""),
                content = content,
                senderName = sender,
                senderObjectId = stripSenderUrl(m.str("from")).mriToObjectId(),
                timestamp = parseTimestamp(m.str("composeTime").ifEmpty { m.str("composetime") }),
                reactions = parseReactions(m.optJSONObject("properties")?.optJSONArray("emotions")),
            )
        }

        private fun parseTeamList(arr: JSONArray): List<Team> =
            arr.objects().map { t ->
                Team(
                    id = t.optString("id"),
                    displayName = t.optString("displayName", "Team"),
                    groupId = t.optJSONObject("teamSiteInformation")?.optString("groupId", "") ?: "",
                    channels =
                        (t.optJSONArray("channels") ?: JSONArray()).objects().map { c ->
                            Channel(id = c.optString("id"), displayName = c.optString("displayName", "Channel"))
                        },
                )
            }

        // ─── Send message ────────────────────────────────────────────

        suspend fun sendTextMessage(
            conversationId: String,
            text: String,
            clientMessageId: String,
        ) = sendMessageInternal(conversationId, text.escapeForTeamsHtml(), clientMessageId)

        suspend fun sendHtmlMessage(
            conversationId: String,
            html: String,
            clientMessageId: String,
            amsReferences: List<String> = emptyList(),
        ) = sendMessageInternal(conversationId, html, clientMessageId, amsReferences)

        private suspend fun sendMessageInternal(
            conversationId: String,
            htmlContent: String,
            messageId: String,
            amsReferences: List<String> = emptyList(),
        ) {
            if (isDemoMode) return
            val token = getToken(SCOPE_IC3)
            val me = getMe()
            val now = Instant.now().toString()

            val body =
                JSONObject().apply {
                    put("id", "-1")
                    put("type", "Message")
                    put("conversationid", conversationId)
                    put("conversation_link", "blah/$conversationId")
                    put("from", "8:orgid:${me.id}")
                    put("composetime", now)
                    put("originalarrivaltime", now)
                    put("content", htmlContent)
                    put("messagetype", "RichText/Html")
                    put("contenttype", "Html")
                    put("imdisplayname", me.displayName)
                    put("clientmessageid", messageId)
                    put("call_id", "")
                    put("state", 0)
                    put("version", "0")
                    put("amsreferences", JSONArray(amsReferences))
                    put(
                        "properties",
                        JSONObject().apply {
                            put("importance", "")
                            put("subject", JSONObject.NULL)
                            put("title", "")
                            put("cards", "[]")
                            put("links", "[]")
                            put("mentions", "[]")
                            put("onbehalfof", JSONObject.NULL)
                            put("files", "[]")
                            put("policy_violation", JSONObject.NULL)
                            put("format_variant", "TEAMS")
                        },
                    )
                    put("post_type", "Standard")
                    put("cross_post_channels", JSONArray())
                }

            httpPost(
                url = "${regionConfig.chatsvcBase()}/conversations/$conversationId/messages",
                body = body.toString(),
                contentType = "application/json",
                token = token,
            )
        }

        /** Adds or takes back your reaction [key] on a chat message. */
        suspend fun setReaction(
            conversationId: String,
            messageId: String,
            key: String,
            remove: Boolean,
        ) {
            if (isDemoMode) return
            val path = "/conversations/${Uri.encode(conversationId)}/messages/${Uri.encode(messageId)}/properties?name=emotions"
            val body =
                JSONObject()
                    .put("emotions", JSONObject().put("key", key).put("value", System.currentTimeMillis()))
                    .toString()
            // Only DELETE takes a reaction back: a PUT with a zero time keeps it.
            val method = if (remove) "DELETE" else "PUT"
            val token = getToken(SCOPE_IC3)
            try {
                httpSend(method, regionConfig.chatsvcCloudBase() + path, body, token)
            } catch (e: UnknownHostException) {
                // Some DNS servers and VPNs do not know the .microsoft domain yet.
                Log.w(TAG, "Reaction host not found, trying teams.microsoft.com")
                httpSend(method, regionConfig.chatsvcBase() + path, body, token)
            }
        }

        suspend fun editMessage(
            conversationId: String,
            messageId: String,
            html: String,
            hasFiles: Boolean = false,
        ) {
            if (isDemoMode) return
            val token = getToken(SCOPE_IC3)
            val url = messageUrl(conversationId, messageId)
            val body =
                JSONObject()
                    .put("id", messageId)
                    .put("content", html)
                    .put("messagetype", "RichText/Html")
                    .put("contenttype", "text")
                    .put("properties", JSONObject().put("edittime", System.currentTimeMillis().toString()))
            // Always read again: a picture without a preview is attached too, but the chat does not show it.
            ChatMessageComposer.keepAttachments(body, JSONObject(httpGet(url, token)), hasFiles)
            httpSend("PUT", url, body.toString(), token)
        }

        suspend fun deleteMessage(
            conversationId: String,
            messageId: String,
        ) {
            if (isDemoMode) return
            httpSend("DELETE", "${messageUrl(conversationId, messageId)}?behavior=softDelete", null, getToken(SCOPE_IC3))
        }

        private fun messageUrl(
            conversationId: String,
            messageId: String,
        ) = "${regionConfig.chatsvcBase()}/conversations/${Uri.encode(conversationId)}/messages/${Uri.encode(messageId)}"

        private suspend fun httpSend(
            method: String,
            url: String,
            body: String?,
            token: String,
        ) = withContext(Dispatchers.IO) {
            val request =
                Request
                    .Builder()
                    .url(url)
                    .method(method, body?.toRequestBody("application/json".toMediaType()))
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", USER_AGENT)
                    .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw HttpException.fromResponse(response.code, response.body.string())
                }
            }
        }

        // ─── HTTP PUT helper ─────────────────────────────────────────

        internal suspend fun httpPut(
            url: String,
            body: String,
            contentType: String,
            token: String,
        ) = withContext(Dispatchers.IO) {
            val requestBody = body.toRequestBody(contentType.toMediaType())
            val request =
                Request
                    .Builder()
                    .url(url)
                    .put(requestBody)
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", USER_AGENT)
                    .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw HttpException.fromResponse(response.code, response.body.string())
                }
            }
        }

        // ─── Parsing helpers ─────────────────────────────────────────

        private val IMAGE_FILE_TYPES = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp", "svg")

        private fun parseFileAttachmentImages(properties: JSONObject?): List<String> {
            val filesStr = properties?.optString("files", "") ?: return emptyList()
            if (filesStr.isBlank()) return emptyList()
            return try {
                val files = JSONArray(filesStr)
                files.objects().mapNotNull { file ->
                    val fileType = file.optString("fileType", "").lowercase()
                    if (fileType !in IMAGE_FILE_TYPES ||
                        ChatMessageComposer.isBlockedFile(file)
                    ) {
                        return@mapNotNull null
                    }
                    val preview = file.optJSONObject("filePreview")
                    preview?.str("previewUrl")?.ifEmpty { null }
                }
            } catch (e: Exception) {
                emptyList()
            }
        }

        private fun parseReactions(
            emotions: JSONArray?,
            myUserId: String = "",
        ): List<Reaction> {
            if (emotions == null) return emptyList()
            return emotions.objects().mapNotNull { e ->
                val key = e.optString("key", "")
                val users = e.optJSONArray("users")?.objects().orEmpty()
                val count = users.size
                // Teams keeps a key with no users after the last person takes theirs back.
                if (count == 0) return@mapNotNull null
                val mine = myUserId.isNotEmpty() && users.any { it.optString("mri").mriToObjectId() == myUserId }
                val semiIdx = key.indexOf(';')
                if (semiIdx > 0) {
                    val name = key.substring(0, semiIdx)
                    val objectId = key.substring(semiIdx + 1)
                    val imageUrl =
                        cachedTenantId?.let { tid ->
                            regionConfig.customEmojiUrl(tid, objectId)
                        }
                    Reaction(emoji = name, count = count, imageUrl = imageUrl, key = key, mine = mine)
                } else {
                    Reaction(emoji = emojiManager.getEmoji(key), count = count, key = key, mine = mine)
                }
            }
        }

        @Volatile private var cachedTenantId: String? = null

        private fun ensureTenantId(token: String) {
            if (cachedTenantId != null) return
            cachedTenantId = extractTenantIdFromJwt(token)
        }

        private fun extractTenantIdFromJwt(token: String): String? = extractClaimFromJwt(token, "tid")

        private fun extractClaimFromJwt(
            token: String,
            claim: String,
        ): String? {
            val parts = token.split(".")
            if (parts.size != 3) return null
            return try {
                val payload = String(android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING))
                JSONObject(payload).str(claim).takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }
    }

class TenantAccessException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Parse Teams/Graph API timestamps (ISO-8601, local, or epoch millis) to LocalDateTime. */
fun parseTimestamp(ts: String): LocalDateTime {
    if (ts.isBlank()) return LocalDateTime.MIN
    // Truncate fractional seconds beyond 3 digits (.NET sends 7) for Instant.parse compat
    val normalized = ts.replace(FRACTIONAL_SECONDS_REGEX, "$1")
    return try {
        LocalDateTime.ofInstant(Instant.parse(normalized), ZoneId.systemDefault())
    } catch (_: Exception) {
        try {
            val local = LocalDateTime.parse(normalized.removeSuffix("Z"), DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            local
                .atZone(java.time.ZoneOffset.UTC)
                .withZoneSameInstant(ZoneId.systemDefault())
                .toLocalDateTime()
        } catch (_: Exception) {
            ts
                .toLongOrNull()
                ?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }
                ?: LocalDateTime.MIN
        }
    }
}
