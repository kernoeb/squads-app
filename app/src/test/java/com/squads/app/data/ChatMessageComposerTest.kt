package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatMessageComposerTest {
    @Test
    fun `compose includes AMS inline image markup and amsReferences`() {
        val img =
            AmsUploadedImage(
                objectId = "0-weu-d1-abc123",
                url = "https://eu-api.asm.skype.com/v1/objects/0-weu-d1-abc123/views/imgpsh_fullsize",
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

        val (plain, html) = ChatMessageComposer.parseNonImageFiles(props)

        assertTrue(plain.contains("📎 report.pdf"))
        assertTrue(html.contains("href=\"https://contoso.sharepoint.com/report.pdf\""))
        assertTrue(plain.contains("⚠ app-release.apk (blocked by security policy)"))
        assertTrue(html.contains("⚠ app-release.apk"))
        // Unblocked images are handled by parseFileAttachmentImages, not duplicated here.
        assertTrue(!plain.contains("photo.png"))
    }

    @Test
    fun `escaped SharePoint links are not repeated`() {
        val file = JSONObject().put("objectUrl", "https://example.org/file?a=1&b=2")
        val props = JSONObject().put("files", JSONArray().put(file))
        val html = """<a href="https://example.org/file?a=1&amp;b=2">Report</a>"""
        assertEquals("" to "", ChatMessageComposer.parseNonImageFiles(props, html))
    }

    @Test
    fun `blocked image with a preview gets a warning`() {
        val file = JSONObject("""{"fileType":"png","state":"blocked","filePreview":{"previewUrl":"https://example.org/p"}}""")
        val props = JSONObject().put("files", JSONArray().put(file))
        assertTrue(ChatMessageComposer.isBlockedFile(file, props, 1))
        assertTrue(ChatMessageComposer.parseNonImageFiles(props).first.contains("blocked by security policy"))
    }
}
