package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class ChatMessageComposerTest {
    @Test
    fun `compose includes AMS inline image markup and amsReferences`() {
        val img =
            AmsUploadedImage(
                objectId = "0-weu-d1-abc123",
                url = "https://eu-prod.asyncgw.teams.microsoft.com/v1/objects/0-weu-d1-abc123/views/imgpsh_fullsize",
                filename = "photo.jpg",
                width = 1920,
                height = 1080,
            )
        val composed = ChatMessageComposer.compose(text = "See attached", images = listOf(img))

        assertEquals(listOf("0-weu-d1-abc123"), composed.amsReferences)
        assertEquals(listOf(img.url), composed.imageUrls)
        assertTrue(composed.html.contains("itemtype=\"http://schema.skype.com/AMSImage\""))
        assertTrue(composed.html.contains("itemid=\"0-weu-d1-abc123\""))
        assertTrue(composed.html.contains("width=\"1920\" height=\"1080\""))
        assertTrue(composed.html.contains("<p>See attached</p>"))
    }

    @Test
    fun `parseNonImageFiles renders regular files as links and blocked apk as security warning`() {
        val files =
            JSONArray()
                .put(
                    JSONObject()
                        .put("fileName", "report.pdf")
                        .put("fileType", "pdf")
                        .put("state", "active")
                        .put("objectUrl", "https://contoso.sharepoint.com/report.pdf"),
                ).put(
                    JSONObject()
                        .put("fileName", "app-release.apk")
                        .put("fileType", "apk")
                        .put("state", "blocked"),
                ).put(
                    JSONObject()
                        .put("fileName", "photo.png")
                        .put("fileType", "png")
                        .put("state", "active")
                        .put("objectUrl", "https://contoso.sharepoint.com/photo.png"),
                )
        val props = JSONObject().put("files", files.toString()).put("policy_violation", "blocked")

        val html = ChatMessageComposer.parseNonImageFiles(props)

        assertTrue(html.contains("report.pdf</a>"))
        assertTrue(html.contains("href=\"https://contoso.sharepoint.com/report.pdf\""))
        assertTrue(html.contains("blocked by security policy"))
        assertTrue(html.contains("⚠ app-release.apk"))
        // Unblocked images are handled by parseFileAttachmentImages, not duplicated here.
        assertFalse(html.contains("photo.png"))
        assertEquals(
            listOf(
                SharedFile("report.pdf", "https://contoso.sharepoint.com/report.pdf", isBlocked = false),
                SharedFile("app-release.apk", null, isBlocked = true),
            ),
            ChatMessageComposer.sharedFiles(html),
        )
        assertEquals(listOf("pdf", "apk"), ChatMessageComposer.sharedFiles(html).map { it.kind })
    }

    @Test
    fun `escaped SharePoint links are not repeated`() {
        val file = JSONObject().put("objectUrl", "https://example.org/file?a=1&b=2")
        val props = JSONObject().put("files", JSONArray().put(file))
        val html = """<a href="https://example.org/file?a=1&amp;b=2">Report</a>"""
        assertEquals("", ChatMessageComposer.parseNonImageFiles(props, html))
    }

    @Test
    fun `blocked image with a preview gets a warning`() {
        val file = JSONObject("""{"fileType":"png","state":"blocked","filePreview":{"previewUrl":"https://example.org/p"}}""")
        val props = JSONObject().put("files", JSONArray().put(file))
        assertTrue(ChatMessageComposer.isBlockedFile(file))
        assertTrue(ChatMessageComposer.parseNonImageFiles(props).contains("blocked by security policy"))
    }

    @Test
    fun `a false malware flag and a message policy do not block a clean file`() {
        val file = JSONObject("""{"fileName":"ok.pdf","malware":false,"objectUrl":"https://example.org/ok.pdf"}""")
        val props = JSONObject().put("files", JSONArray().put(file)).put("policy_violation", JSONObject("""{"overridden":true}"""))
        assertTrue(ChatMessageComposer.parseNonImageFiles(props).contains("href="))
        assertFalse(ChatMessageComposer.isBlockedFile(file.put("malware", JSONObject().put("verdict", "clean"))))
        assertTrue(ChatMessageComposer.isBlockedFile(file.put("malware", JSONObject().put("verdict", "malicious"))))
    }

    @Test
    fun `deleted messages with leftover file metadata are tombstones`() {
        val props = JSONObject().put("files", JSONArray().put(JSONObject().put("fileName", "old.pdf")))
        assertFalse(ChatMessageComposer.isDeleted(props))
        assertFalse(ChatMessageComposer.isDeleted(props.put("deletetime", 0)))
        assertTrue(ChatMessageComposer.isDeleted(props.put("deletetime", "1700000000000")))
    }

    @Test
    fun `an edit keeps the files, and is refused when a file is missing`() {
        val files = "[{\"fileName\":\"report.pdf\"}]"
        val original =
            JSONObject().put("properties", JSONObject().put("files", files)).put("amsreferences", JSONArray().put("img-1"))
        val edit = JSONObject().put("properties", JSONObject().put("edittime", "1"))
        ChatMessageComposer.keepAttachments(edit, original, hasFiles = true)
        assertEquals(files, edit.getJSONObject("properties").getString("files"))
        assertEquals("1", edit.getJSONObject("properties").getString("edittime"))
        assertEquals("img-1", edit.getJSONArray("amsreferences").getString(0))
        assertThrows(IllegalStateException::class.java) { ChatMessageComposer.keepAttachments(edit, JSONObject(), hasFiles = true) }
    }

    @Test
    fun `the chat list names what a message without text holds`() {
        fun preview(
            text: String = "",
            images: List<String> = emptyList(),
            files: String = "",
        ) = ChatMessage(
            id = "1",
            content = text,
            senderName = "Ana",
            senderId = "ana",
            timestamp = LocalDateTime.of(2026, 12, 24, 10, 0),
            imageUrls = images,
            fileNoticesHtml = files,
        ).listPreview()

        assertEquals("hello", preview(text = "hello", files = "<p>📎 a.pdf</p>"))
        assertEquals("Sent a photo", preview(images = listOf("https://x.com/a.png")))
        assertEquals("Sent an attachment", preview(files = "<p>📎 a.pdf</p>"))
        assertEquals("", preview())
    }
}
