package com.squads.app.data.push

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// Subscribe on Main.immediate before Trouter requests a token: guest revocations are not replayed.
internal fun CoroutineScope.observePushSession(
    authenticated: StateFlow<Boolean>,
    activeTenantId: StateFlow<String?>,
    guestRevoked: SharedFlow<Unit>,
    stop: () -> Unit,
) {
    launch {
        guestRevoked.collect {
            if (activeTenantId.value != null) stop()
        }
    }
    launch {
        authenticated.first { !it }
        stop()
    }
}
