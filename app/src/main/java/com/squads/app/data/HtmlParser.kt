package com.squads.app.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

private val EMOJI_IMG_DOMAINS =
    setOf(
        "statics.teams.cdn.office.net",
        "statics.teams.microsoft.com",
        "emojipedia-us.s3.amazonaws.com",
    )

// Non-breaking spaces are kept inside a line: the sender may have typed them, and the
// text must match what they typed for optimistic-send dedup.
private val ANY_WS = Regex("\\s+")
private const val LINE_BREAK = '\uE001'
private val WS_AROUND_NEWLINE = Regex("[ \u00A0]*\n[ \u00A0]*")
private val EXCESS_NEWLINES = Regex("\n{3,}")

// Leading spaces and runs of spaces, which HTML would otherwise collapse.
private val KEPT_SPACE = Regex("(?<= ) |^ ")
private val LINE_END = Regex("\r?\n")
private val HTML_TAG = Regex("<[a-zA-Z/!]")
private val STYLE_WIDTH = Regex("(?<![-\\w])width\\s*:\\s*([0-9]+)(?:\\.[0-9]+)?\\s*px", RegexOption.IGNORE_CASE)
private val STYLE_HEIGHT = Regex("(?<![-\\w])height\\s*:\\s*([0-9]+)(?:\\.[0-9]+)?\\s*px", RegexOption.IGNORE_CASE)
private val FONT_SIZE = Regex("font-size\\s*:\\s*([0-9.]+)\\s*(px|pt)", RegexOption.IGNORE_CASE)

// Only entities closed by ';'. Without it, "?a=1&times=2" in a URL would become "?a=1×=2".
private val CLOSED_ENTITY = Regex("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]*);")

// Invisible separator after a list item's number, so the bubble can tell it from text the sender typed.
const val LIST_NUMBER_MARK = '\u2063'

// Invisible marks around inline code, where the bubble draws its background.
const val CODE_MARK = '\u2062'

// Invisible mark at the end of each paragraph, where the bubble adds the small gap Teams shows.
const val PARAGRAPH_END_MARK = '\u2064'

// Teams marks reply quotes with this itemtype. A plain <blockquote> is a quote the
// sender typed, and is part of the message.
private const val REPLY_SELECTOR = "blockquote[itemtype=http://schema.skype.com/Reply]"
private const val RICH_CONTENT_SELECTOR =
    "a[href], [itemtype=http://schema.skype.com/Mention], b, strong, i, em, u, s, strike, del, code, pre, codeblock, " +
        "ul, ol, table, blockquote, h1, h2, h3, h4, h5, h6, hr, sub, sup, mark, big, small, font, [style*=color]"

// Marks the blocks shown in a box. One inside a list, a table or another quote stays in its text.
private const val FRAME_ATTR = "data-squads-frame"
private val FRAME_PARENTS = setOf("html", "body", "div", "p", "span")

data class ParsedMessage(
    val text: String,
    val imageUrls: List<String>,
    val replyToName: String? = null,
    val replyToPreview: String? = null,
)

sealed interface ContentBlock {
    data class Text(
        val html: String,
        val frame: Frame = Frame.NONE,
    ) : ContentBlock

    /** The box Teams draws around a code block or a quote. */
    enum class Frame { NONE, CODE, QUOTE }

    /** [width] and [height] are the size given in the message HTML, in CSS pixels, when known. */
    data class Image(
        val url: String,
        val width: Int? = null,
        val height: Int? = null,
    ) : ContentBlock
}

object HtmlParser {
    /**
     * Returns the message content as HTML. Messages of type "Text", and content with no tags
     * at all, are plain text: "a <b> c" is not a tag and line breaks are kept. Entities are
     * decoded first in case the server escaped them.
     */
    fun messageHtml(
        content: String,
        messageType: String,
    ): String =
        if (messageType == "Text" || !HTML_TAG.containsMatchIn(content)) {
            content
                .replace(CLOSED_ENTITY) { Parser.unescapeEntities(it.value, false) }
                .escapeForTeamsHtml()
        } else {
            content
        }

    /** The reply quote at the top of a message, kept as is when the message is edited. */
    fun replyQuoteHtml(html: String): String? {
        val doc = Jsoup.parse(html)
        doc.outputSettings().prettyPrint(false)
        return doc.selectFirst(REPLY_SELECTOR)?.outerHtml()
    }

    /** The images of a message, out of its reply quote, as HTML: those before its first text, then the others. */
    fun imagesAroundText(html: String): Pair<String, String> {
        val doc = Jsoup.parse(html)
        doc.outputSettings().prettyPrint(false)
        resolveEmojis(doc)
        doc.select(REPLY_SELECTOR).remove()
        val before = StringBuilder()
        val after = StringBuilder()
        var textSeen = false
        doc.body().traverse { node, _ ->
            if (node is TextNode && !node.isBlank) textSeen = true
            if (node is Element && node.tagName() == "img") {
                (if (textSeen) after else before).append("<p>").append(node.outerHtml()).append("</p>")
            }
        }
        return before.toString() to after.toString()
    }

    /** True when the message, out of its reply quote, has mentions, links or formatting that plain text would lose. */
    fun hasRichContent(html: String): Boolean {
        val doc = Jsoup.parse(html)
        doc.select(REPLY_SELECTOR).remove()
        // Turns a font size that differs from normal text into <big> or <small>.
        keepFontSizes(doc)
        return doc.selectFirst(RICH_CONTENT_SELECTOR) != null
    }

    fun parseMessage(html: String): ParsedMessage {
        if (html.isBlank()) return ParsedMessage("", emptyList())
        val doc = Jsoup.parse(html.replace(LINE_BREAK.toString(), ""))
        resolveEmojis(doc)

        val reply = doc.selectFirst(REPLY_SELECTOR)
        var replyToName: String? = null
        var replyToPreview: String? = null
        if (reply != null) {
            replyToName = reply.selectFirst("strong")?.text()
            replyToPreview = reply.selectFirst("[itemprop=preview]")?.text()
            doc.select(REPLY_SELECTOR).remove()
        }

        val imageUrls =
            doc
                .select("img[src]")
                .map { it.attr("src") }
                .filter { it.startsWith("https://") }

        doc.select("img").remove()
        inlineCellBlocks(doc)
        for (pre in doc.select("pre, codeblock")) {
            pre.codeTextNodes().forEach { it.text(it.wholeText.replace('\n', LINE_BREAK)) }
        }
        doc.select("br").forEach { it.replaceWith(TextNode(LINE_BREAK.toString())) }
        doc.select("div, p, li, tr, pre, blockquote, h1, h2, h3, h4, h5, h6").forEach { it.prepend(LINE_BREAK.toString()) }
        doc.select("td, th").forEach { it.append(" ") }

        // Line breaks typed in the HTML source (Teams sends "\r\n" between tags) are only
        // spaces. Real breaks come from the markers above. doc.text() would lose those too,
        // and the text must keep them for optimistic-send dedup of multi-line messages.
        val text =
            doc
                .body()
                .wholeText()
                .replace(ANY_WS, " ")
                .replace(LINE_BREAK, '\n')
                .replace(WS_AROUND_NEWLINE, "\n")
                .replace(EXCESS_NEWLINES, "\n\n")
                .trim()

        return ParsedMessage(text, imageUrls, replyToName, replyToPreview)
    }

    /**
     * Builds the blocks shown in a message bubble. Every [ContentBlock.Text] holds HTML,
     * so [plainText] is escaped when there is no [contentHtml].
     */
    fun messageBlocks(
        contentHtml: String,
        plainText: String,
        imageUrls: List<String>,
    ): List<ContentBlock> {
        val key = BlocksKey(contentHtml, plainText, imageUrls)
        synchronized(blocksCache) { blocksCache[key] }?.let { return it }
        val blocks =
            parseContentBlocks(
                if (contentHtml.isEmpty()) plainText.escapeForTeamsHtml() else messageHtml(contentHtml, ""),
                imageUrls,
            )
        synchronized(blocksCache) { blocksCache[key] = blocks }
        return blocks
    }

    private data class BlocksKey(
        val html: String,
        val text: String,
        val imageUrls: List<String>,
    )

    // The API fills this cache off the main thread, so a chat's rows do not parse HTML when they first appear.
    private val blocksCache =
        object : LinkedHashMap<BlocksKey, List<ContentBlock>>(BLOCKS_CACHE_SIZE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<BlocksKey, List<ContentBlock>>) = size > BLOCKS_CACHE_SIZE
        }

    private const val BLOCKS_CACHE_SIZE = 1000

    fun clearCache() = synchronized(blocksCache) { blocksCache.clear() }

    fun parseContentBlocks(
        html: String,
        extraImageUrls: List<String> = emptyList(),
    ): List<ContentBlock> {
        if (html.isBlank() && extraImageUrls.isEmpty()) return emptyList()
        val doc = Jsoup.parse(html)
        doc.outputSettings().prettyPrint(false)
        resolveEmojis(doc)
        doc.select(REPLY_SELECTOR).remove()
        // Only https images may be rendered; drop data:, file:, content:, http:, etc.
        doc.select("img").filterNot { isSafeImageUrl(it.attr("src")) }.forEach { it.remove() }
        inlineCellBlocks(doc)
        markFrames(doc)
        keepCodeLayout(doc)
        flattenTables(doc)
        keepFontSizes(doc)
        numberOrderedLists(doc)
        markParagraphEnds(doc)

        val blocks = mutableListOf<ContentBlock>()
        val images = mutableListOf<String>()

        fun addText(
            element: Element,
            html: String,
            frame: ContentBlock.Frame = ContentBlock.Frame.NONE,
        ) {
            if (element.text().replace(PARAGRAPH_END_MARK, ' ').isNotBlank()) blocks.add(ContentBlock.Text(html.trim(), frame))
        }

        // Cut the tree at each image and box. Both sides keep its ancestors, so a link or
        // quote around an image still wraps the text before and after it.
        val rest = doc
        while (true) {
            val cut = rest.body().selectFirst("img[src], [$FRAME_ATTR]") ?: break
            val before = rest.clone()
            cutAround(before.body(), nodeAt(before, pathTo(cut)), keepBefore = true)
            addText(before.body(), before.body().html())
            if (cut.hasAttr(FRAME_ATTR)) {
                val frame = if (cut.tagName() == "blockquote") ContentBlock.Frame.QUOTE else ContentBlock.Frame.CODE
                cut.removeAttr(FRAME_ATTR)
                addText(cut, cut.outerHtml(), frame)
            } else {
                images.add(cut.attr("src"))
                val size = imageSize(cut)
                blocks.add(ContentBlock.Image(cut.attr("src"), size?.first, size?.second))
            }
            cutAround(rest.body(), cut, keepBefore = false)
        }
        addText(rest.body(), rest.body().html())

        for (url in extraImageUrls) {
            if (url !in images && isSafeImageUrl(url)) {
                blocks.add(ContentBlock.Image(url))
            }
        }

        return blocks
    }

    // The size lets the bubble keep room for the image before it loads.
    private fun imageSize(img: Element): Pair<Int, Int>? {
        val style = img.attr("style")
        val width = img.attr("width").toPositiveIntOrNull() ?: STYLE_WIDTH.pixelsIn(style)
        val height = img.attr("height").toPositiveIntOrNull() ?: STYLE_HEIGHT.pixelsIn(style)
        return if (width != null && height != null) width to height else null
    }

    private fun Regex.pixelsIn(style: String): Int? = find(style)?.groupValues?.get(1)?.toPositiveIntOrNull()

    private fun String.toPositiveIntOrNull(): Int? = trim().toIntOrNull()?.takeIf { it > 0 }

    private fun pathTo(node: Node): List<Int> =
        generateSequence(node) { it.parentNode() }
            .takeWhile { it.parentNode() != null }
            .map { it.siblingIndex() }
            .toList()
            .reversed()

    private fun nodeAt(
        root: Node,
        path: List<Int>,
    ): Node = path.fold(root) { node, i -> node.childNode(i) }

    // Removes [node] and, at every level up to [root], the siblings after it (keepBefore)
    // or before it.
    private fun cutAround(
        root: Element,
        node: Node,
        keepBefore: Boolean,
    ) {
        var current = node
        while (current !== root) {
            val parent = current.parentNode() ?: break
            val siblings = parent.childNodes().toList()
            val i = current.siblingIndex()
            (if (keepBefore) siblings.drop(i + 1) else siblings.take(i)).forEach { it.remove() }
            current = parent
        }
        node.remove()
    }

    private fun markFrames(doc: Document) {
        doc.select("[$FRAME_ATTR]").removeAttr(FRAME_ATTR)
        for (el in doc.select("pre, codeblock, blockquote")) {
            if (el.selectFirst("img") == null && el.parents().all { it.tagName() in FRAME_PARENTS }) el.attr(FRAME_ATTR, "")
        }
    }

    private fun Element.codeTextNodes(): List<TextNode> = allElements.flatMap { it.textNodes() }

    // Html.fromHtml does not know <pre>: it would join all lines of a code block and
    // drop the indentation.
    private fun keepCodeLayout(doc: Document) {
        for (code in doc.select("code")) {
            if (code.parents().any { it.tagName() == "pre" || it.tagName() == "codeblock" }) continue
            code.prependChild(TextNode(CODE_MARK.toString()))
            code.appendChild(TextNode(CODE_MARK.toString()))
        }
        for (pre in doc.select("pre, codeblock")) {
            for (textNode in pre.codeTextNodes()) {
                textNode.wholeText.split(LINE_END).forEachIndexed { i, line ->
                    if (i > 0) textNode.before(Element("br"))
                    textNode.before(TextNode(line.replace("\t", "    ").replace(KEPT_SPACE, "\u00A0")))
                }
                textNode.remove()
            }
            val tt = Element("tt")
            pre.childNodes().toList().forEach { tt.appendChild(it) }
            pre.appendChild(tt)
            pre.tagName("div")
        }
        doc.select("code").tagName("tt")
    }

    // Teams puts a <p> in each table cell. Left in place, it would put each cell on its own line.
    private fun inlineCellBlocks(doc: Document) {
        for (block in doc.select("td p, td div, th p, th div")) {
            block.after(TextNode(" "))
            block.unwrap()
        }
    }

    // Html.fromHtml does not know tables either: all cells would run together on one line.
    private fun flattenTables(doc: Document) {
        // Inner tables come later in document order, so reversing handles them first.
        for (table in doc.select("table").reversed()) {
            val rows =
                table.select("tr").joinToString("") { row ->
                    "<div>" + row.children().joinToString(" | ") { it.html() } + "</div>"
                }
            table.after("<div>$rows</div>")
            table.remove()
        }
    }

    // Html.fromHtml puts no space between paragraphs. An empty paragraph is already a blank line.
    private fun markParagraphEnds(doc: Document) {
        for (p in doc.select("p")) {
            if (p.text().isNotBlank()) p.appendChild(TextNode(PARAGRAPH_END_MARK.toString()))
        }
    }

    // Html.fromHtml shows every list item with a bullet. Each item of a numbered list gets its
    // number and LIST_NUMBER_MARK in front, which the bubble turns back into a numbered margin.
    private fun numberOrderedLists(doc: Document) {
        for (ol in doc.select("ol").reversed()) {
            val first = ol.attr("start").toIntOrNull() ?: 1
            ol.children().filter { it.tagName() == "li" }.forEachIndexed { i, li ->
                firstBlockIn(li).prependChild(TextNode("${first + i}.$LIST_NUMBER_MARK"))
            }
            ol.removeAttr("start").tagName("ul")
        }
    }

    // A <p> or <div> starts a new line, so a number left before it would stand alone on its own line.
    private fun firstBlockIn(li: Element): Element {
        var target = li
        while (true) {
            val first = target.childNodes().firstOrNull { it !is TextNode || !it.isBlank }
            if (first !is Element || first.tagName() !in setOf("p", "div")) return target
            target = first
        }
    }

    // Html.fromHtml ignores font-size in style, but knows <big> (x1.25) and <small> (x0.8).
    // Sizes are relative to the 14px body text of Teams.
    private fun keepFontSizes(doc: Document) {
        for (el in doc.select("[style*=font-size]")) {
            val match = FONT_SIZE.find(el.attr("style")) ?: continue
            val value = match.groupValues[1].toFloatOrNull() ?: continue
            val px = if (match.groupValues[2].equals("pt", ignoreCase = true)) value * 4 / 3 else value
            val tags =
                when {
                    px >= 22 -> listOf("big", "big")
                    px >= 16 -> listOf("big")
                    px <= 12 -> listOf("small")
                    else -> emptyList()
                }
            for (tag in tags) {
                val wrapper = Element(tag)
                el.childNodes().toList().forEach { wrapper.appendChild(it) }
                el.appendChild(wrapper)
            }
        }
    }

    private fun isSafeImageUrl(url: String): Boolean = url.startsWith("https://")

    private fun resolveEmojis(doc: Document) {
        doc.select("emoji").forEach { el ->
            val alt = el.attr("alt")
            if (alt.isNotEmpty()) el.replaceWith(TextNode(alt)) else el.remove()
        }
        doc.select("img[src]").forEach { img ->
            if (isEmojiImage(img.attr("src"), img)) {
                val alt = img.attr("alt")
                if (alt.isNotEmpty()) img.replaceWith(TextNode(alt)) else img.remove()
            }
        }
    }

    private fun isEmojiImage(
        url: String,
        img: org.jsoup.nodes.Element,
    ): Boolean {
        if (img.attr("itemtype") == "http://schema.skype.com/Emoji") return true
        if (EMOJI_IMG_DOMAINS.any { url.contains(it) }) return true
        if (url.contains("/emoticons/") || url.contains("/emoji/")) return true
        return false
    }
}

/**
 * Trims whitespace at both ends, but keeps the non-breaking spaces just before the first
 * character: they are the indentation of a code block.
 */
fun CharSequence.trimKeepingIndent(): CharSequence {
    val first = indexOfFirst { !it.isWhitespace() }
    if (first < 0) return subSequence(0, 0)
    var start = first
    while (start > 0 && this[start - 1] == '\u00A0') start--
    return subSequence(start, indexOfLast { !it.isWhitespace() } + 1)
}

/** Escape plain text for safe embedding in Teams HTML messages. */
fun String.escapeForTeamsHtml(): String =
    replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("\n", "<br>")
