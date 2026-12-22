package com.squads.app.data

import com.squads.app.data.db.toDomain
import com.squads.app.data.db.toEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MailApiTest {
    @Test
    fun `cached list item retains its HTML body offline`() {
        val row = JSONObject("""{"id":"msg","receivedDateTime":"2026-12-22T12:00:00Z","body":{"content":"<b>Offline</b>"}}""")
        val mail = MailApi.parseMailMessage(row, "inbox").toEntity().toDomain()
        assertEquals("<b>Offline</b>", mail.body)
    }

    @Test
    fun `only referenced inline images are hidden from the attachment list`() =
        runBlocking {
            val mail = MailApi.parseMailMessage(JSONObject()).copy(body = """<img src="cid:used">""")

            fun file(
                id: String,
                type: String = "image/png",
                size: Long = 100,
            ) = JSONObject()
                .put("@odata.type", "#microsoft.graph.fileAttachment")
                .put("id", id)
                .put("isInline", true)
                .put("size", size)
                .put("contentType", type)
            val attachments =
                JSONArray()
                    .put(file("logo"))
                    .put(file("unused"))
                    .put(file("missing"))
                    .put(file("document", "application/pdf"))
                    .put(file("large", size = 100_000_000))
            val resolved =
                MailApi.resolveAttachments(mail, attachments) { id ->
                    when (id) {
                        "logo" -> JSONObject("""{"contentId":"used","contentBytes":"AQID"}""")
                        "unused" -> JSONObject("""{"contentId":"other","contentBytes":"BAUG"}""")
                        "missing" -> JSONObject()
                        else -> throw AssertionError("Unexpected inline fetch: $id")
                    }
                }
            assertTrue(resolved.body.contains("data:image/png;base64,AQID"))
            assertEquals(listOf("unused", "missing", "document", "large"), resolved.attachments.map { it.id })
        }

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
