package com.squads.app.data

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MailApiTest {
    @Test
    fun `only Graph file attachments support the download action`() {
        fun attachment(type: String) = JSONObject().put("@odata.type", "#microsoft.graph.$type")
        assertTrue(MailApi.isFileAttachment(attachment("fileAttachment")))
        assertFalse(MailApi.isFileAttachment(attachment("referenceAttachment")))
        assertFalse(MailApi.isFileAttachment(attachment("itemAttachment")))
        assertFalse(MailApi.isFileAttachment(JSONObject()))
    }

    @Test
    fun `isAllowedGraphUrl allows only microsoft graph host`() {
        assertTrue(MailApi.isAllowedGraphUrl("https://graph.microsoft.com/v1.0/me/messages?\$skip=25"))
        assertFalse(MailApi.isAllowedGraphUrl("https://evil.example/v1.0/me/messages"))
        assertFalse(MailApi.isAllowedGraphUrl("http://graph.microsoft.com/v1.0/me/messages"))
    }
}
