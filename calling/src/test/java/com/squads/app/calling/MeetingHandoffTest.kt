package com.squads.app.calling

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MeetingHandoffTest {
    private val conflict = mapOf("code" to 409, "subCode" to 5704)

    @Test fun `defer only the preliminary subscription conflict`() {
        assertTrue(isMeetingHandoff(conflict, meeting = true, outgoing = true))
        assertFalse(isMeetingHandoff(conflict, meeting = false, outgoing = true))
        assertFalse(isMeetingHandoff(conflict, meeting = true, outgoing = false))
        assertFalse(isMeetingHandoff(conflict + ("subCode" to 1), true, true))
        assertFalse(isMeetingHandoff(conflict + ("code" to 403), true, true))
        assertFalse(isMeetingHandoff(emptyMap(), true, true))
    }
}
