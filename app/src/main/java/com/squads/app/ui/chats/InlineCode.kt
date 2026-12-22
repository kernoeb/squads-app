package com.squads.app.ui.chats

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import com.squads.app.data.CODE_MARK

// Inline code gets a background, as in Teams. The marks HtmlParser put around it become
// thin spaces inside the background, so the text does not touch its edges.
internal fun Spanned.withInlineCode(backgroundColor: Int): Spanned {
    if (indexOf(CODE_MARK) < 0) return this
    val out = SpannableStringBuilder(this)
    var start = out.indexOf(CODE_MARK)
    while (start >= 0) {
        val end = out.indexOf(CODE_MARK, start + 1)
        if (end < 0) {
            out.delete(start, start + 1)
            break
        }
        out.replace(start, start + 1, THIN_SPACE)
        out.replace(end, end + 1, THIN_SPACE)
        out.setSpan(BackgroundColorSpan(backgroundColor), start, end + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        start = out.indexOf(CODE_MARK, end + 1)
    }
    return out
}

private const val THIN_SPACE = "\u2009"
