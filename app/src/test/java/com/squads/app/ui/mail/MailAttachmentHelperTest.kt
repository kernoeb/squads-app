package com.squads.app.ui.mail

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class MailAttachmentHelperTest {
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
