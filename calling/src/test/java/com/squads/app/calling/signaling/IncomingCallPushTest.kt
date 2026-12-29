package com.squads.app.calling.signaling

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.Base64

class IncomingCallPushTest {
    private fun push(gp: String) = JSONObject().put("evt", 107).put("gp", gp).toString()

    private fun encoded(json: String) = Base64.getEncoder().encodeToString(json.toByteArray())

    private fun call(debug: String = "") =
        """{"callNotification":{"from":{"id":"8:orgid:a","displayName":"Ann"},"links":{"attach":"https://x.test/a/b"}}$debug}"""

    @Test
    fun `a push that cannot be read is ignored`() {
        listOf("not base64 !", encoded("not json"), encoded("[]")).forEach {
            assertNull(TrouterCallEventParser.decodeIncomingCallPush(push(it)))
        }
        assertNull(TrouterCallEventParser.decodeIncomingCallPush("{"))
    }

    @Test
    fun `the call id of Teams is kept`() {
        val json = call(""","debugContent":{"callId":"id-1"}""")
        assertEquals("id-1", TrouterCallEventParser.decodeIncomingCallPush(push(encoded(json)))?.callId)
    }

    @Test
    fun `a missing call id is replaced by one that fits in a callback path`() {
        val id = TrouterCallEventParser.decodeIncomingCallPush(push(encoded(call())))?.callId
        assertNotNull(id)
        assertFalse("/" in id!!)
    }
}
