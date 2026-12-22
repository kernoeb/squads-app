package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MailApiTest {
    @Test
    fun `isAllowedGraphUrl allows only microsoft graph host`() {
        assertTrue(MailApi.isAllowedGraphUrl("https://graph.microsoft.com/v1.0/me/messages?\$skip=25"))
        assertFalse(MailApi.isAllowedGraphUrl("https://evil.example/v1.0/me/messages"))
        assertFalse(MailApi.isAllowedGraphUrl("http://graph.microsoft.com/v1.0/me/messages"))
    }
}
