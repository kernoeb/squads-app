package com.squads.app.calling

import com.squads.app.calling.media.AudioRoute
import com.squads.app.calling.media.AudioRouteManager
import com.squads.app.calling.service.CallNotificationManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class CallEngineTest {
    private val events = MutableSharedFlow<CallEvent>()
    private val started = AtomicInteger()

    // Teams never answers, so a call stays in the state it started in.
    private val host =
        mockk<CallHost>(relaxed = true) {
            every { isDemoMode } returns false
            every { currentSurl } returns "https://surl.test"
            every { events } returns this@CallEngineTest.events
            coEvery { getMe() } coAnswers {
                started.incrementAndGet()
                awaitCancellation()
            }
        }

    private val engine =
        CallEngine(
            context = mockk(relaxed = true),
            api = host,
            telecom = mockk(relaxed = true),
            notifications = mockk(relaxed = true),
            relayClient = mockk(relaxed = true),
            signaling = mockk(relaxed = true),
            webRtc = mockk(relaxed = true),
            audioRoutes =
                mockk<AudioRouteManager>(relaxed = true) {
                    every { activeRoute } returns MutableStateFlow(AudioRoute.EARPIECE)
                    every { availableRoutes } returns MutableStateFlow(emptyList())
                    every { isNearEar } returns MutableStateFlow(false)
                },
            lockScreen = mockk(relaxed = true),
        )

    private val phase get() = engine.uiState.value.phase

    private suspend fun ring(
        id: String,
        name: String,
    ) {
        val call =
            """{"callNotification":{"from":{"id":"8:orgid:$id","displayName":"$name"},""" +
                """"links":{"attach":"https://x.test/$id"}},"debugContent":{"callId":"$id"}}"""
        val body = JSONObject().put("evt", 107).put("gp", Base64.getEncoder().encodeToString(call.toByteArray()))
        withTimeout(2_000) { events.subscriptionCount.first { it > 0 } }
        events.emit(CallEvent.IncomingCallPush(body.toString()))
        // The engine takes one event at a time, so it is done with the push once it takes this one.
        events.emit(CallEvent.CallCallback("https://x.test/none", null, "{}"))
    }

    private suspend fun ringing(name: String) =
        withTimeout(2_000) { engine.uiState.first { (it.phase as? CallPhase.IncomingRinging)?.callerName == name } }

    @Test
    fun `two calls started together make one call`() =
        runBlocking<Unit> {
            val together = CyclicBarrier(2)
            listOf("ann", "bob")
                .map {
                    thread {
                        together.await()
                        engine.callUser(it, it)
                    }
                }.forEach { it.join() }
            withTimeout(2_000) { while (started.get() == 0) delay(10) }
            delay(200)
            assertEquals(1, started.get())
        }

    @Test
    fun `a push that arrives as a call starts does not replace it`() =
        runBlocking<Unit> {
            engine.callUser("ann", "Ann")
            assertEquals("Ann", assertInstanceOf(CallPhase.Outgoing::class.java, phase).title)
            ring("1", "Bob")
            assertEquals("Ann", assertInstanceOf(CallPhase.Outgoing::class.java, phase).title)
        }

    @Test
    fun `a late tap on an old notification leaves the next call ringing`() =
        runBlocking<Unit> {
            ring("1", "Ann")
            ringing("Ann")
            val old = engine.notificationSession
            engine.applyNotificationAction(old, CallNotificationManager.ACTION_DECLINE)
            assertInstanceOf(CallPhase.Ended::class.java, phase)

            ring("2", "Bob")
            ringing("Bob")
            engine.applyNotificationAction(old, CallNotificationManager.ACTION_DECLINE)
            engine.applyNotificationAction(old, CallNotificationManager.ACTION_ANSWER)
            engine.applyNotificationAction(null, CallNotificationManager.ACTION_DECLINE)
            assertInstanceOf(CallPhase.IncomingRinging::class.java, phase)
        }
}
