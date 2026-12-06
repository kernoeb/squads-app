package com.squads.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

/** Message types that carry something to show: typed text, and cards posted by apps. */
internal val SHOWN_MESSAGE_TYPES = setOf("RichText/Html", "Text", MEDIA_CARD_TYPE)

internal const val MEDIA_CARD_TYPE = "RichText/Media_Card"

/**
 * Turns the cards that apps post (Adaptive, hero, thumbnail and connector cards) into the simple
 * HTML the message renderer already handles: paragraphs, bold, italics and links.
 */
internal object CardHtml {
    /** HTML for a `RichText/Media_Card` message, whose card sits base64-encoded in a `<Swift b64="…">` tag. */
    fun fromMediaCard(content: String): String? {
        val b64 = SWIFT_B64.find(content)?.groupValues?.get(1) ?: return null
        return runCatching {
            val json = String(Base64.getMimeDecoder().decode(b64), Charsets.UTF_8)
            fromAttachments(JSONObject(json).optJSONArray("attachments") ?: return null)
        }.getOrNull()
    }

    /** HTML for the `cards` property of a message: a JSON array of attachments, sent as a string. */
    fun fromCardsProperty(cards: String): String? = runCatching { fromAttachments(JSONArray(cards)) }.getOrNull()

    /**
     * Joins a message and the card from its `cards` property. Apps often put only a summary of the
     * card, or an empty attachment tag, in the message, so that text is dropped when the card repeats it.
     */
    fun withCard(
        messageHtml: String,
        cardHtml: String?,
    ): String {
        if (cardHtml == null) return messageHtml
        val message = HtmlParser.parseMessage(messageHtml)
        // An image has no text to compare, but the card does not show it, so it stays.
        if (message.imageUrls.isNotEmpty()) return messageHtml + cardHtml
        val text = plain(message.text)
        return if (text.isEmpty() || plain(HtmlParser.parseMessage(cardHtml).text).contains(text)) cardHtml else messageHtml + cardHtml
    }

    private fun plain(text: String): String = text.replace(WHITESPACE, " ").trim()

    private fun fromAttachments(attachments: JSONArray): String? {
        val html = StringBuilder()
        attachments.objects().forEach { card(it.str("contentType"), it.optJSONObject("content"), html) }
        return html.toString().ifBlank { null }
    }

    private fun card(
        contentType: String,
        content: JSONObject?,
        out: StringBuilder,
    ) {
        if (content == null) return
        when {
            contentType.endsWith("card.adaptive") -> {
                elements(content.optJSONArray("body"), out)
                actions(content.optJSONArray("actions"), out)
            }
            contentType.endsWith("card.o365connector") -> connector(content, out)
            else -> hero(content, out)
        }
    }

    private fun elements(
        items: JSONArray?,
        out: StringBuilder,
    ) {
        items?.objects()?.forEach { element(it, out) }
    }

    private fun element(
        e: JSONObject,
        out: StringBuilder,
    ) {
        if (!e.isVisible()) return
        when (e.str("type")) {
            "TextBlock", "RichTextBlock" -> paragraph(inline(e), out)
            "Container" -> elements(e.optJSONArray("items"), out)
            "ColumnSet" -> row(e.optJSONArray("columns")?.objects().orEmpty(), out)
            "Table" -> e.optJSONArray("rows")?.objects()?.forEach { row(it.optJSONArray("cells")?.objects().orEmpty(), out) }
            "FactSet" -> facts(e.optJSONArray("facts"), "title", "value", out)
            "ActionSet" -> actions(e.optJSONArray("actions"), out)
        }
    }

    // Columns sit side by side, such as a label and a value, so their text shares one line.
    // Facts, links and tables cannot fit on that line, so they follow it.
    private fun row(
        holders: List<JSONObject>,
        out: StringBuilder,
    ) {
        val blocks = mutableListOf<JSONObject>()
        paragraph(holders.joinInline(blocks), out)
        blocks.forEach { element(it, out) }
    }

    // The text of a column or cell, with its text blocks on one line.
    private fun List<JSONObject>.joinInline(blocks: MutableList<JSONObject>): String =
        filter { it.isVisible() }
            .map { holder ->
                holder
                    .optJSONArray("items")
                    ?.objects()
                    .orEmpty()
                    .filter { it.isVisible() }
                    .flatMap { if (it.str("type") == "ColumnSet") it.optJSONArray("columns")?.objects().orEmpty() else listOf(it) }
                    .map {
                        when {
                            it.str("type") in BLOCK_TYPES -> {
                                blocks += it
                                ""
                            }
                            it.has("items") -> listOf(it).joinInline(blocks)
                            else -> inline(it)
                        }
                    }.filter { it.isNotBlank() }
                    .joinToString(" ")
            }.filter { it.isNotBlank() }
            .joinToString(" ")

    private fun inline(e: JSONObject): String =
        when (e.str("type")) {
            "TextBlock" -> bold(markdown(e.str("text")), e)
            "RichTextBlock" -> {
                val inlines = e.optJSONArray("inlines") ?: JSONArray()
                // An inline is a TextRun object, or a plain string.
                (0 until inlines.length()).joinToString("") { i ->
                    when (val run = inlines.opt(i)) {
                        is String -> escape(run)
                        is JSONObject -> bold(escape(run.str("text")), run)
                        else -> ""
                    }
                }
            }
            else -> ""
        }

    private fun bold(
        html: String,
        e: JSONObject,
    ): String = if (html.isNotBlank() && e.str("weight").equals("bolder", ignoreCase = true)) "<b>$html</b>" else html

    private fun JSONObject.isVisible(): Boolean = optBoolean("isVisible", true)

    private fun actions(
        actions: JSONArray?,
        out: StringBuilder,
    ) {
        actions?.objects()?.forEach { a ->
            val url = a.str("url")
            if (a.str("type") == "Action.OpenUrl" && url.isNotBlank()) link(url, a.str("title").ifBlank { url }, out)
        }
    }

    private fun connector(
        c: JSONObject,
        out: StringBuilder,
    ) {
        c.str("title").takeIf { it.isNotBlank() }?.let { paragraph("<b>${markdown(it)}</b>", out) }
        paragraph(markdown(c.str("text")), out)
        c.optJSONArray("sections")?.objects()?.forEach { s ->
            s.str("activityTitle").takeIf { it.isNotBlank() }?.let { paragraph("<b>${markdown(it)}</b>", out) }
            paragraph(markdown(s.str("activitySubtitle")), out)
            paragraph(markdown(s.str("activityText")), out)
            s.str("title").takeIf { it.isNotBlank() }?.let { paragraph("<b>${markdown(it)}</b>", out) }
            paragraph(markdown(s.str("text")), out)
            facts(s.optJSONArray("facts"), "name", "value", out)
        }
        c.optJSONArray("potentialAction")?.objects()?.forEach { a ->
            val url =
                a
                    .optJSONArray("targets")
                    ?.objects()
                    ?.firstOrNull()
                    ?.str("uri")
                    .orEmpty()
            if (url.isNotBlank()) link(url, a.str("name").ifBlank { url }, out)
        }
    }

    private fun hero(
        c: JSONObject,
        out: StringBuilder,
    ) {
        c.str("title").takeIf { it.isNotBlank() }?.let { paragraph("<b>${markdown(it)}</b>", out) }
        paragraph(markdown(c.str("subtitle")), out)
        paragraph(markdown(c.str("text")), out)
        c.optJSONArray("buttons")?.objects()?.forEach { b ->
            val url = b.str("value")
            if (b.str("type") == "openUrl" && url.isNotBlank()) link(url, b.str("title").ifBlank { url }, out)
        }
    }

    private fun facts(
        facts: JSONArray?,
        nameKey: String,
        valueKey: String,
        out: StringBuilder,
    ) {
        facts?.objects()?.forEach { f ->
            paragraph("<b>${markdown(f.str(nameKey))}</b> ${markdown(f.str(valueKey))}", out)
        }
    }

    private fun paragraph(
        html: String,
        out: StringBuilder,
    ) {
        if (html.isNotBlank()) out.append("<p>").append(html).append("</p>")
    }

    private fun link(
        url: String,
        title: String,
        out: StringBuilder,
    ) {
        out
            .append("<p><a href=\"")
            .append(escape(url))
            .append("\">")
            .append(escape(title))
            .append("</a></p>")
    }

    // The small Markdown subset cards use: links, bold, italics and line breaks.
    // Links are set aside first, so a "_" or "**" in a URL is never read as emphasis.
    private fun markdown(text: String): String {
        val links = mutableListOf<String>()
        val marked =
            escape(text.replace(LINK_MARK, ""))
                .replace(MD_LINK) {
                    links += "<a href=\"${it.groupValues[2]}\">${emphasis(it.groupValues[1])}</a>"
                    LINK_MARK
                }
        return emphasis(marked)
            .split(LINK_MARK)
            .reduceIndexed { i, acc, part -> acc + links[i - 1] + part }
            .replace("\n", "<br>")
    }

    private fun emphasis(html: String): String =
        html
            .replace(MD_BOLD) { "<b>${it.groupValues[1]}</b>" }
            .replace(MD_ITALIC) { "<i>${it.groupValues[1]}</i>" }

    private fun escape(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private val BLOCK_TYPES = setOf("FactSet", "ActionSet", "Table")
    private val WHITESPACE = Regex("""\s+""")
    private const val LINK_MARK = "\uE000"
    private val SWIFT_B64 = Regex("""<Swift\s+b64="([^"]+)"""")
    private val MD_LINK = Regex("""\[([^\]]+)]\(((?:https?|mailto):[^)\s]+)\)""")
    private val MD_BOLD = Regex("""\*\*(.+?)\*\*""")
    private val MD_ITALIC = Regex("""(?<![\w*])_(.+?)_(?!\w)""")
}
