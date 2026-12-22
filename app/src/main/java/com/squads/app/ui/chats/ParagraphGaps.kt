package com.squads.app.ui.chats

import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.LineHeightSpan
import com.squads.app.data.PARAGRAPH_END_MARK

// Adds a gap under each paragraph HtmlParser marked, as Teams does. The last one gets none,
// so the bubble does not end on an empty band.
internal fun Spanned.withParagraphGaps(gapPx: Int): Spanned {
    if (indexOf(PARAGRAPH_END_MARK) < 0) return this
    val out = SpannableStringBuilder(this)
    var mark = out.lastIndexOf(PARAGRAPH_END_MARK)
    while (mark >= 0) {
        out.delete(mark, mark + 1)
        if (mark < out.length && out[mark] == '\n') {
            val start = out.lastIndexOf('\n', mark - 1) + 1
            out.setSpan(ParagraphGapSpan(gapPx), start, mark + 1, Spanned.SPAN_PARAGRAPH)
        }
        mark = if (mark > 0) out.lastIndexOf(PARAGRAPH_END_MARK, mark - 1) else -1
    }
    return out
}

private class ParagraphGapSpan(
    private val gapPx: Int,
) : LineHeightSpan {
    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartv: Int,
        lineHeight: Int,
        fm: Paint.FontMetricsInt,
    ) {
        val spanned = text as? Spanned ?: return
        // Only the paragraph's last line, and never the last line of the text.
        if (end != spanned.getSpanEnd(this) || end >= text.length) return
        fm.descent += gapPx
        fm.bottom += gapPx
    }
}
