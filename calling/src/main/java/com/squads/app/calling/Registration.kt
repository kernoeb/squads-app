package com.squads.app.calling

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun awaitRegistration(
    registered: Flow<Boolean>,
    address: () -> String?,
    active: Flow<Boolean>,
    timeoutMs: Long = 20_000L,
): String? =
    withTimeoutOrNull(timeoutMs) {
        registered
            .combine(active) { ready, waiting ->
                waiting to if (waiting && ready) address() else null
            }.first { (waiting, url) -> !waiting || url != null }
            .second
    }
