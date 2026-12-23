package com.squads.app.viewmodel

import com.squads.app.data.ChatMessage
import com.squads.app.data.Reaction
import com.squads.app.data.db.toDomain
import com.squads.app.data.db.toEntity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDateTime

class MessageActionsTest {
    private fun message(
        reactions: List<Reaction> = emptyList(),
        html: String = "hello",
        fromMe: Boolean = true,
        id: String = "1700000000000",
        images: List<String> = emptyList(),
    ) = ChatMessage(
        id = id,
        content = "hello",
        contentHtml = html,
        senderName = "You",
        senderId = "me",
        timestamp = LocalDateTime.of(2026, 12, 22, 10, 0),
        isFromMe = fromMe,
        reactions = reactions,
        imageUrls = images,
    )

    @Test
    fun `cached file notices stay out of the edit field and the outgoing HTML`() {
        val notice = """<p>📎 <a href="https://example.org/report">report.pdf</a></p>"""
        val cached = message().copy(fileNoticesHtml = notice).toEntity("chat").toDomain()
        assertTrue(cached.canEdit())
        assertTrue(cached.hasAttachedFiles())
        assertEquals("hello", cached.content)
        assertEquals(notice, cached.fileNoticesHtml)
        assertEquals("updated", editedHtml(cached, "updated"))
    }

    @Test
    fun `a new reaction is added as yours`() {
        val result = message().withReactionToggled("like", "👍")
        assertEquals(listOf(Reaction("👍", 1, key = "like", mine = true)), result.reactions)
    }

    @Test
    fun `joining someone else's reaction counts you in`() {
        val result = message(listOf(Reaction("👍", 2, key = "like"))).withReactionToggled("like", "👍")
        assertEquals(listOf(Reaction("👍", 3, key = "like", mine = true)), result.reactions)
    }

    @Test
    fun `taking back a shared reaction keeps the others`() {
        val result = message(listOf(Reaction("👍", 2, key = "like", mine = true))).withReactionToggled("like", "👍")
        assertEquals(listOf(Reaction("👍", 1, key = "like", mine = false)), result.reactions)
    }

    @Test
    fun `taking back the only reaction removes the chip`() {
        val result = message(listOf(Reaction("👍", 1, key = "like", mine = true))).withReactionToggled("like", "👍")
        assertTrue(result.reactions.isEmpty())
    }

    @Test
    fun `an edited reply keeps its quote`() {
        val quote =
            "<blockquote itemtype=\"http://schema.skype.com/Reply\"><strong>Ana</strong>" +
                "<div itemprop=\"preview\">see you</div></blockquote>"
        val html = editedHtml(message(html = "$quote<p>old</p>"), "new <text>")
        assertEquals("$quote<p>new &lt;text&gt;</p>", html)
    }

    @Test
    fun `an edited plain message is escaped text`() {
        assertEquals("a &amp; b<br>c", editedHtml(message(), "a & b\nc"))
    }

    @Test
    fun `an edit keeps the images on their side of the text, but not the emoji`() {
        val first = "<img src=\"https://example.com/a.png\" itemid=\"a\" width=\"10\">"
        val last = "<img src=\"https://example.com/b.png\" itemid=\"b\">"
        val emoji = "<img src=\"https://example.com/smile.png\" itemtype=\"http://schema.skype.com/Emoji\" alt=\"x\">"
        val html = "<p>$first</p><p>old $emoji</p><p>$last</p>"
        val original = message(html = html, images = listOf("https://example.com/a.png", "https://example.com/b.png"))
        assertEquals("<p>$first</p><p>new</p><p>$last</p>", editedHtml(original, "new"))
        assertFalse(original.hasAttachedFiles())
    }

    @Test
    fun `a picture sent as a file counts as an attached file`() {
        assertTrue(message(images = listOf("https://example.com/a.png")).hasAttachedFiles())
    }

    @Test
    fun `only your own sent text can be edited`() {
        assertTrue(message().canEdit())
        assertFalse(message(fromMe = false).canEdit())
        assertFalse(message(id = "${LOCAL_ID_PREFIX}42").canEdit())
        assertTrue(message(images = listOf("https://example.com/a.png")).canEdit())
        assertFalse(message(images = listOf("https://example.com/a.png")).copy(content = "").canEdit())
        assertTrue(message(images = listOf("https://example.com/a.png")).canDelete())
    }

    @Test
    fun `a message with a mention, a link or formatting cannot be edited`() {
        val mention = "<p>Hi <span itemtype=\"http://schema.skype.com/Mention\" itemid=\"0\">Ana</span></p>"
        assertFalse(message(html = mention).canEdit())
        assertFalse(message(html = "<p>see <a href=\"https://example.com\">this</a></p>").canEdit())
        assertFalse(message(html = "<p><b>bold</b></p>").canEdit())
        assertFalse(message(html = "<p><span style=\"color:#ff0000\">red</span></p>").canEdit())
        assertFalse(message(html = "<p><span style=\"font-size:24px\">big</span></p>").canEdit())
        assertTrue(message(html = "<p><span style=\"font-size:14px\">normal</span></p>").canEdit())
        val quote =
            "<blockquote itemtype=\"http://schema.skype.com/Reply\"><strong>Ana</strong>" +
                "<div itemprop=\"preview\">see you</div></blockquote>"
        assertTrue(message(html = "$quote<p>plain</p>").canEdit())
    }

    private fun react(key: String): (ChatMessage) -> ChatMessage? = { if (it.hasMyReaction(key)) it else it.withReactionToggled(key, key) }

    @Test
    fun `two refused reactions both go away`() {
        val original = message()
        val pending = PendingActions(original)
        val first = pending.start(original, react("like"))!!
        pending.start(first, react("heart"))
        assertFalse(pending.finish(react("like"), accepted = false))
        assertTrue(pending.finish(react("heart"), accepted = false))
        assertEquals(original, pending.toRestore)
    }

    @Test
    fun `a refused edit goes away and an accepted reaction stays`() {
        val original = message()
        val edit = { msg: ChatMessage -> msg.copy(content = "new", contentHtml = "new", isEdited = true) }
        val pending = PendingActions(original)
        val edited = pending.start(original, edit)!!
        pending.start(edited, react("like"))
        pending.finish(edit, accepted = false)
        pending.finish(react("like"), accepted = true)
        assertEquals(original.withReactionToggled("like", "like"), pending.toRestore)
    }

    @Test
    fun `accepted actions restore nothing`() {
        val original = message()
        val pending = PendingActions(original)
        pending.start(original, react("like"))
        assertTrue(pending.finish(react("like"), accepted = true))
        assertEquals(null, pending.toRestore)
    }
}
