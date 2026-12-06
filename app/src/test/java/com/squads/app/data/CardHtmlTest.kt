package com.squads.app.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64

class CardHtmlTest {
    private fun mediaCard(attachmentsJson: String): String {
        val b64 = Base64.getEncoder().encodeToString("""{"attachments":$attachmentsJson}""".toByteArray())
        return """<URIObject type="SWIFT.1">Card - access it on <a href="https://example.com">x</a>. """ +
            """<Title>Card</Title><Swift b64="$b64"/></URIObject>"""
    }

    private fun textCard(text: String) =
        """[{"contentType":"application/vnd.microsoft.card.adaptive","content":{"body":[{"type":"TextBlock","text":"$text"}]}}]"""

    private val adaptive =
        """
        [{"contentType":"application/vnd.microsoft.card.adaptive","content":{"type":"AdaptiveCard","body":[
          {"type":"Container","items":[
            {"type":"TextBlock","text":"Build **42** finished"},
            {"type":"TextBlock","text":"See [the report](https://example.com/r?a=1&b=2)"}
          ]},
          {"type":"ColumnSet","columns":[
            {"type":"Column","items":[{"type":"TextBlock","text":"Owner:"}]},
            {"type":"Column","items":[{"type":"Image","url":"https://example.com/a.png"}]},
            {"type":"Column","items":[{"type":"TextBlock","text":"Jane Doe"}]}
          ]},
          {"type":"FactSet","facts":[{"title":"Status","value":"Done"}]},
          {"type":"ActionSet","actions":[
            {"type":"Action.OpenUrl","title":"Open","url":"https://example.com/o"},
            {"type":"Action.Submit","title":"Sign in"}
          ]}
        ]}}]
        """.trimIndent()

    @Test
    fun `media card turns an adaptive card into paragraphs and links`() {
        val html = CardHtml.fromMediaCard(mediaCard(adaptive))!!
        assertEquals(
            "<p>Build <b>42</b> finished</p>" +
                "<p>See <a href=\"https://example.com/r?a=1&amp;b=2\">the report</a></p>" +
                "<p>Owner: Jane Doe</p>" +
                "<p><b>Status</b> Done</p>" +
                "<p><a href=\"https://example.com/o\">Open</a></p>",
            html,
        )
    }

    @Test
    fun `media card text reaches the message parser`() {
        val parsed = HtmlParser.parseMessage(CardHtml.fromMediaCard(mediaCard(adaptive))!!)
        assertTrue(parsed.text.contains("Build 42 finished"))
        assertTrue(parsed.text.contains("Owner: Jane Doe"))
        assertFalse(parsed.text.contains("Sign in"))
    }

    @Test
    fun `card text is escaped so it cannot inject html`() {
        val card = textCard("a <script>x</script> & b")
        assertEquals("<p>a &lt;script&gt;x&lt;/script&gt; &amp; b</p>", CardHtml.fromMediaCard(mediaCard(card)))
    }

    @Test
    fun `markdown links only keep web and mail schemes`() {
        val card = textCard("[x](javascript:alert)")
        assertEquals("<p>[x](javascript:alert)</p>", CardHtml.fromMediaCard(mediaCard(card)))
    }

    @Test
    fun `underscores and stars in link urls are not read as emphasis`() {
        val card = textCard("**[a](https://x.com/_layouts/a) and [b](https://y.com/b_)**")
        assertEquals(
            "<p><b><a href=\"https://x.com/_layouts/a\">a</a> and <a href=\"https://y.com/b_\">b</a></b></p>",
            CardHtml.fromMediaCard(mediaCard(card)),
        )
    }

    @Test
    fun `rich text accepts plain string inlines and any case of bolder`() {
        val card =
            """[{"contentType":"application/vnd.microsoft.card.adaptive","content":{"body":[""" +
                """{"type":"TextBlock","text":"Title","weight":"Bolder"},""" +
                """{"type":"TextBlock","text":"hidden","isVisible":false},""" +
                """{"type":"RichTextBlock","inlines":["plain ",{"type":"TextRun","text":"strong","weight":"Bolder"}]}""" +
                """]}}]"""
        assertEquals("<p><b>Title</b></p><p>plain <b>strong</b></p>", CardHtml.fromCardsProperty(card))
    }

    @Test
    fun `cards property is read the same way`() {
        val html = CardHtml.fromCardsProperty(adaptive)!!
        assertTrue(html.startsWith("<p>Build <b>42</b> finished</p>"))
    }

    @Test
    fun `connector card shows title, section text, facts and actions`() {
        val card =
            """
            [{"contentType":"application/vnd.microsoft.card.o365connector","content":{
              "title":"Issue updated",
              "sections":[{"activityTitle":"Jane changed the status","facts":[{"name":"Status","value":"In progress"}]}],
              "potentialAction":[{"@type":"OpenUri","name":"View","targets":[{"os":"default","uri":"https://example.com/i/1"}]}]
            }}]
            """.trimIndent()
        assertEquals(
            "<p><b>Issue updated</b></p><p><b>Jane changed the status</b></p>" +
                "<p><b>Status</b> In progress</p><p><a href=\"https://example.com/i/1\">View</a></p>",
            CardHtml.fromCardsProperty(card),
        )
    }

    @Test
    fun `hero card shows title, text and link buttons`() {
        val card =
            """[{"contentType":"application/vnd.microsoft.card.hero","content":{"title":"Hello","text":"_Welcome_ here",""" +
                """"buttons":[{"type":"openUrl","title":"Go","value":"https://example.com"}]}}]"""
        assertEquals(
            "<p><b>Hello</b></p><p><i>Welcome</i> here</p><p><a href=\"https://example.com\">Go</a></p>",
            CardHtml.fromCardsProperty(card),
        )
    }

    @Test
    fun `missing or broken cards give null`() {
        assertNull(CardHtml.fromMediaCard("<URIObject>no card</URIObject>"))
        assertNull(CardHtml.fromMediaCard("""<Swift b64="not base64!"/>"""))
        assertNull(CardHtml.fromCardsProperty("not json"))
        assertNull(CardHtml.fromCardsProperty("""[{"contentType":"application/vnd.microsoft.card.adaptive","content":{"body":[]}}]"""))
    }
}
