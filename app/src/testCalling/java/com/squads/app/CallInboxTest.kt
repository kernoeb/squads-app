package com.squads.app

import com.squads.app.calling.CallEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CallInboxTest {
    private val inbox = CallInbox()

    @Test
    fun `ordinary messages stay in the chat pipeline`() {
        assertFalse(inbox.callback("/messages", JSONObject()))
        assertFalse(inbox.incoming(JSONObject().put("evt", 100)))
    }

    @Test
    fun `call callbacks preserve encoding and body`() =
        runBlocking {
            val next = async(start = CoroutineStart.UNDISPATCHED) { inbox.events.first() }
            val payload = JSONObject().put("body", "encoded").put("headers", JSONObject().put("Content-Encoding", "gzip"))
            assertTrue(inbox.callback("/callAgent/1", payload))
            assertEquals(CallEvent.CallCallback("/callAgent/1", "gzip", "encoded"), withTimeout(1000) { next.await() })
        }

    @Test
    fun `both incoming call events reach the engine`() =
        runBlocking {
            for (type in listOf(107, 109)) {
                val next = async(start = CoroutineStart.UNDISPATCHED) { inbox.events.first() }
                val body = JSONObject().put("evt", type)
                assertTrue(inbox.incoming(body))
                assertEquals(CallEvent.IncomingCallPush(body.toString()), withTimeout(1000) { next.await() })
            }
        }
}
