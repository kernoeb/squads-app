package com.squads.app.ui.mail

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

class MailAttachmentHelperTest {
    @Test
    fun `large download writes in chunks and publishes only when complete`(
        @TempDir cache: File,
    ) = runBlocking {
        val block = ByteArray(64 * 1024)
        val file =
            MailAttachmentHelper.downloadToCache(cache, MailAttachmentHelper.generation, "report.pdf") { sink ->
                repeat(1600) { sink.write(block) }
                assertFalse(cache.resolve("mail_attachments/report.pdf").exists())
            }
        assertEquals(100L * 1024 * 1024, file?.length())
    }

    @Test
    fun `failed download never overwrites an earlier file`(
        @TempDir cache: File,
    ) {
        val dir = cache.resolve("mail_attachments").apply { mkdir() }
        val original = dir.resolve("a.pdf").apply { writeText("original") }
        assertThrows(IOException::class.java) {
            runBlocking {
                MailAttachmentHelper.downloadToCache(cache, MailAttachmentHelper.generation, "a.pdf") {
                    it.write(1)
                    throw IOException("Disconnected")
                }
            }
        }
        assertEquals("original", original.readText())
        assertEquals(listOf("a.pdf"), dir.list()?.toList())
    }

    @Test
    fun `logout during a download prevents publishing it`(
        @TempDir cache: File,
    ) = runBlocking {
        val file =
            MailAttachmentHelper.downloadToCache(cache, MailAttachmentHelper.generation, "a.pdf") {
                it.write(1)
                MailAttachmentHelper.clearCache(cache)
            }
        assertNull(file)
        assertFalse(cache.resolve("mail_attachments").exists())
    }

    @Test
    fun `a generic content type is replaced by the one of the file extension`() {
        val byExtension = { ext: String -> if (ext == "pdf") "application/pdf" else null }
        assertEquals("application/pdf", MailAttachmentHelper.mimeTypeFor("application/octet-stream", "PDF", byExtension))
        assertEquals("application/pdf", MailAttachmentHelper.mimeTypeFor("", "pdf", byExtension))
        assertEquals("image/png", MailAttachmentHelper.mimeTypeFor("image/png; name=a.png", "pdf", byExtension))
        assertEquals("application/octet-stream", MailAttachmentHelper.mimeTypeFor("application/octet-stream", "xyz", byExtension))
        assertEquals("*/*", MailAttachmentHelper.mimeTypeFor("", "", byExtension))
    }

    @Test
    fun `session cleanup removes only attachments and invalidates unfinished downloads`(
        @TempDir cache: File,
    ) {
        val unrelated = cache.resolve("other").apply { writeText("keep") }
        val attachments = cache.resolve("mail_attachments").apply { mkdir() }
        attachments.resolve("file.pdf").writeText("private")
        val previous = MailAttachmentHelper.generation
        MailAttachmentHelper.clearCache(cache)
        assertFalse(attachments.exists())
        assertTrue(unrelated.exists())
        assertNotEquals(previous, MailAttachmentHelper.generation)
    }
}
