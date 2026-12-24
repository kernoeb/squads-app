package com.squads.app.data

// Keep Socket.IO frames inside the 60 s server budget, even in the background.
internal fun heartbeatDelay(
    background: Boolean,
    inboundAgeMs: Long,
): Long =
    when {
        // One early probe at the idle boundary. OkHttp still enforces WebSocket pong timeouts.
        background && inboundAgeMs >= 60_000L -> 40_000L
        inboundAgeMs >= 45_000L -> 15_000L
        background -> 45_000L
        else -> 25_000L
    }
