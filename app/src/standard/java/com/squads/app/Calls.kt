package com.squads.app

import androidx.compose.runtime.Composable
import org.json.JSONObject
import javax.inject.Inject

@Suppress("UNUSED_PARAMETER")
class CallLifecycle
    @Inject
    constructor() {
        fun setAppInBackground(background: Boolean) = Unit

        fun hangUp() = Unit

        suspend fun teardownOnLogout() = Unit
    }

@Suppress("UNUSED_PARAMETER")
class CallInbox
    @Inject
    constructor() {
        fun callback(
            url: String,
            payload: JSONObject,
        ) = false

        fun incoming(body: JSONObject) = false
    }

@Composable
fun CallingOverlay(app: @Composable () -> Unit) = app()

@Suppress("UNUSED_PARAMETER")
@Composable
fun CallButtons(
    peer: String,
    title: String,
    chat: String,
) = Unit

@Suppress("UNUSED_PARAMETER")
@Composable
fun JoinMeeting(
    url: String?,
    title: String,
    onJoin: () -> Unit,
) = false
