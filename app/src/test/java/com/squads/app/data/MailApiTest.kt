package com.squads.app.data

import com.squads.app.data.db.toDomain
import com.squads.app.data.db.toEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
            val mail =
                MailApi
                    .parseMailMessage(
                        JSONObject(),
                    ).copy(body = """<img src="cid:used"><img src="cid:octet"><img src="cid:big">""")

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
                    .put(file("octet-image", "application/octet-stream"))
                    .put(file("large", size = 100_000_000))
            val resolved =
                MailApi.resolveAttachments(mail, attachments) { id ->
                    when (id) {
                        "logo" -> JSONObject("""{"contentId":"used","contentBytes":"AQID"}""")
                        "unused" -> JSONObject("""{"contentId":"other","contentBytes":"BAUG"}""")
                        "missing" -> JSONObject()
                        "document" -> JSONObject("""{"contentId":"pdf","contentBytes":"JVBE"}""")
                        "octet-image" -> JSONObject("""{"contentId":"octet","contentBytes":"BwgJ"}""")
                        else -> throw AssertionError("Unexpected inline fetch: $id")
                    }
                }
            assertTrue(resolved.body.contains("data:image/png;base64,AQID"))
            // A body image is shown whatever its declared type.
            assertTrue(resolved.body.contains("data:application/octet-stream;base64,BwgJ"))
            // The image too large to inline stays a chip, and the body gets no broken cid: link.
            assertFalse(resolved.body.contains("cid:"))
            assertEquals(listOf("unused", "missing", "document", "large"), resolved.attachments.map { it.id })
        }

    @Test
    fun `cid in the text of an email is left alone`() =
        runBlocking {
            val body = """<p>Customer CID:12345, <a href="https://example.org/?cid:9">placid:x</a></p>"""
            val images = """<img src="cid:gone"><img src=cid:gone><td background='cid:gone' style="background:url(cid:gone)">"""
            val mail = MailApi.parseMailMessage(JSONObject()).copy(body = body + images)
            val resolved = MailApi.resolveAttachments(mail, JSONArray()) { throw AssertionError("Unexpected fetch") }
            assertTrue(resolved.body.startsWith(body)) { resolved.body }
            assertFalse(resolved.body.contains("cid:gone"))
        }

    @Test
    fun `inline images load in parallel`() =
        runBlocking {
            val mail = MailApi.parseMailMessage(JSONObject()).copy(body = """<img src="cid:a"><img src="cid:b">""")

            fun file(id: String) =
                JSONObject()
                    .put("@odata.type", "#microsoft.graph.fileAttachment")
                    .put("id", id)
                    .put("isInline", true)
                    .put("size", 100)
                    .put("contentType", "image/png")
            val bothStarted = CompletableDeferred<Unit>()
            var started = 0
            val resolved =
                withTimeout(5_000) {
                    MailApi.resolveAttachments(mail, JSONArray().put(file("a")).put(file("b"))) { id ->
                        // Each load waits for the other one to start, so a one-at-a-time loop would time out.
                        if (++started == 2) bothStarted.complete(Unit)
                        bothStarted.await()
                        JSONObject().put("contentId", id).put("contentBytes", "AQID")
                    }
                }
            assertFalse(resolved.body.contains("cid:"))
            assertTrue(resolved.attachments.isEmpty())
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
