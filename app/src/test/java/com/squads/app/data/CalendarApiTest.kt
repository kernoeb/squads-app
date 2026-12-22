package com.squads.app.data

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CalendarApiTest {
    @Test
    fun `tentative action and refreshed response use different Graph values`() {
        assertEquals("tentativelyAccept", EventResponse.TENTATIVE.graphAction)
        assertEquals("tentativelyAccepted", EventResponse.TENTATIVE.statusValue)
    }

    @Test
    fun `buildRespondPayload omits empty comment and sets sendResponse`() {
        val json = JSONObject(CalendarApi.buildRespondPayload())
        assertTrue(json.getBoolean("sendResponse"))
        assertFalse(json.has("comment"))
    }

    @Test
    fun `buildRespondPayload includes non-blank comment`() {
        val json = JSONObject(CalendarApi.buildRespondPayload("See you there"))
        assertTrue(json.getBoolean("sendResponse"))
        assertEquals("See you there", json.getString("comment"))
    }
}
