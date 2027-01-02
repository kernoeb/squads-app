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

    @Test
    fun `fetchFolderTree loads nested folders in depth-first pre-order`() =
        runBlocking {
            val responses =
                mapOf(
                    MailApi.mailFoldersUrl() to
                        JSONObject(
                            """{
                            "value": [
                                {"id":"inbox","displayName":"Inbox","parentFolderId":"opaque-root","unreadItemCount":3,"childFolderCount":1},
                                {"id":"sent","displayName":"Sent Items","parentFolderId":"opaque-root","unreadItemCount":0,"childFolderCount":0}
                            ]
                        }""",
                        ),
                    MailApi.mailFoldersUrl("inbox") to
                        JSONObject(
                            """{
                            "value": [
                                {"id":"clients","displayName":"Clients","unreadItemCount":2,"childFolderCount":1}
                            ]
                        }""",
                        ),
                    MailApi.mailFoldersUrl("clients") to
                        JSONObject(
                            """{
                            "value": [
                                {"id":"acme","displayName":"Acme","unreadItemCount":1,"childFolderCount":0}
                            ]
                        }""",
                        ),
                )

            val folders = MailApi.fetchFolderTree { url -> responses.getValue(url) }

            assertEquals(
                listOf("inbox", "clients", "acme", "sent"),
                folders.map { it.id },
            )
            assertEquals(listOf(null, "inbox", "clients", null), folders.map { it.parentFolderId })
            assertEquals(listOf(0, 1, 2, 0), folders.map { it.depth })
            assertEquals(listOf(3, 2, 1, 0), folders.map { it.unreadItemCount })
        }

    @Test
    fun `fetchFolderTree paginates root and child folders and guards nextLink cycles`() =
        runBlocking {
            val rootPage2 = "https://graph.microsoft.com/v1.0/me/mailFolders?\$skip=1"
            val childPage2 = "https://graph.microsoft.com/v1.0/me/mailFolders/inbox/childFolders?\$skip=1"
            val calls = mutableListOf<String>()
            val responses =
                mapOf(
                    MailApi.mailFoldersUrl() to
                        JSONObject(
                            """{
                            "value": [{"id":"inbox","displayName":"Inbox","childFolderCount":2}],
                            "@odata.nextLink": "$rootPage2"
                        }""",
                        ),
                    rootPage2 to
                        JSONObject(
                            """{
                            "value": [{"id":"archive","displayName":"Archive","childFolderCount":0}],
                            "@odata.nextLink": "$rootPage2"
                        }""",
                        ),
                    MailApi.mailFoldersUrl("inbox") to
                        JSONObject(
                            """{
                            "value": [{"id":"c1","displayName":"Alerts","childFolderCount":0}],
                            "@odata.nextLink": "$childPage2"
                        }""",
                        ),
                    childPage2 to
                        JSONObject(
                            """{
                            "value": [{"id":"c2","displayName":"Reports","childFolderCount":0}]
                        }""",
                        ),
                )

            val folders =
                MailApi.fetchFolderTree { url ->
                    calls += url
                    responses.getValue(url)
                }

            assertEquals(listOf("inbox", "c1", "c2", "archive"), folders.map { it.id })
            assertEquals(1, calls.count { it == rootPage2 })
        }

    @Test
    fun `fetchFolderTree keeps parent and sibling folders when one child branch fails`() =
        runBlocking {
            val folders =
                MailApi.fetchFolderTree { url ->
                    when (url) {
                        MailApi.mailFoldersUrl() ->
                            JSONObject(
                                """{
                                "value": [
                                    {"id":"broken","displayName":"Broken","childFolderCount":1},
                                    {"id":"ok","displayName":"OK","childFolderCount":1}
                                ]
                            }""",
                            )
                        MailApi.mailFoldersUrl("broken") -> throw RuntimeException("HTTP 403")
                        MailApi.mailFoldersUrl("ok") ->
                            JSONObject("""{"value":[{"id":"child","displayName":"Child","childFolderCount":0}]}""")
                        else -> throw AssertionError("Unexpected URL: $url")
                    }
                }

            assertEquals(listOf("broken", "ok", "child"), folders.map { it.id })
        }

    @Test
    fun `mail folder URLs encode special characters in folder IDs`() {
        val folderId = "AAMkAG+1/2="
        val foldersUrl = MailApi.mailFoldersUrl(folderId)
        val messagesUrl = MailApi.mailFolderMessagesUrl(folderId, 25)
        assertTrue(foldersUrl.contains("/mailFolders/AAMkAG+1%2F2=/childFolders")) { foldersUrl }
        assertTrue(messagesUrl.contains("/mailFolders/AAMkAG+1%2F2=/messages")) { messagesUrl }
        assertTrue(foldersUrl.contains("childFolderCount")) { foldersUrl }
    }
}
