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
            )
        val composed = ChatMessageComposer.compose(text = "See attached", images = listOf(img))

        assertEquals(listOf("0-weu-d1-abc123"), composed.amsReferences)
        assertEquals(listOf(img.url), composed.imageUrls)
        assertTrue(composed.html.contains("itemtype=\"http://schema.skype.com/AMSImage\""))
        assertTrue(composed.html.contains("itemid=\"0-weu-d1-abc123\""))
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
        val props = JSONObject().put("files", files.toString())

        val (plain, html) = ChatMessageComposer.parseNonImageFiles(props)

        assertTrue(plain.contains("📎 report.pdf"))
        assertTrue(html.contains("href=\"https://contoso.sharepoint.com/report.pdf\""))
        assertTrue(plain.contains("⚠ app-release.apk (blocked by security policy)"))
        assertTrue(html.contains("⚠ app-release.apk"))
        // Unblocked images are handled by parseFileAttachmentImages, not duplicated here.
        assertTrue(!plain.contains("photo.png"))
    }
}
