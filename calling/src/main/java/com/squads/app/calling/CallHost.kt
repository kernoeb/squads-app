package com.squads.app.calling

import kotlinx.coroutines.flow.Flow

data class CallUser(
    val id: String,
    val displayName: String,
)

sealed interface CallEvent {
    data class CallCallback(
        val url: String,
        val contentEncoding: String?,
        val body: String,
    ) : CallEvent

    data class IncomingCallPush(
        val rawBody: String,
    ) : CallEvent
}

interface CallHost {
    val isDemoMode: Boolean
    val isGuest: Boolean
    val region: String?
    val currentSurl: String?
    val validatedNetwork: Long?
    val currentEpid: String
    val events: Flow<CallEvent>

    val registered: Flow<Boolean>

    fun connectForCall()

    /** An error for the log, without the server's reply: it can hold names or meeting details. */
    fun describe(error: Throwable): String

    suspend fun getMe(): CallUser

    suspend fun getIc3Token(): String

    suspend fun httpGet(
        url: String,
        token: String,
        headers: Map<String, String>,
    ): String

    suspend fun httpPostRaw(
        url: String,
        body: String,
        contentType: String,
        headers: Map<String, String>,
        token: String,
    ): String

    suspend fun httpDeleteRaw(
        url: String,
        body: String,
        contentType: String,
        headers: Map<String, String>,
        token: String,
    ): String
}
