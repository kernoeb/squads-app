package com.squads.app.data.push

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PushSessionTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val authenticated = MutableStateFlow(true)
    private val tenant = MutableStateFlow<String?>(null)
    private val revoked = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var stops = 0

    @AfterEach
    fun tearDown() = scope.cancel()

    @Test
    fun `boot service stops when the session expires without a UI`() {
        scope.observePushSession(authenticated, tenant, revoked) { stops++ }
        assertEquals(0, stops)
        authenticated.value = false
        assertEquals(1, stops)
    }

    @Test
    fun `revocation stops guest push but leaves the restored home session alone`() {
        tenant.value = "guest"
        scope.observePushSession(authenticated, tenant, revoked) { stops++ }
        revoked.tryEmit(Unit)
        assertEquals(1, stops)
        tenant.value = null
        revoked.tryEmit(Unit)
        assertEquals(1, stops)
    }

    @Test
    fun `destroyed service cannot stop the next connection`() {
        tenant.value = "guest"
        scope.observePushSession(authenticated, tenant, revoked) { stops++ }
        scope.cancel()
        revoked.tryEmit(Unit)
        authenticated.value = false
        assertEquals(0, stops)
    }
}
