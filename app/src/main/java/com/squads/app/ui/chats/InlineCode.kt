package com.squads.app.ui.chats

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.widget.TextView
import androidx.core.graphics.withClip
import com.squads.app.data.CODE_MARK

// Inline code gets a rounded box, as in Teams. The marks HtmlParser put around it become
// spaces inside the box, so the text does not touch its edges.
internal fun CharSequence.withInlineCode(): CharSequence {
    if (indexOf(CODE_MARK) < 0) return this
    val out = SpannableStringBuilder(this)
    var start = out.indexOf(CODE_MARK)
    while (start >= 0) {
        val end = out.indexOf(CODE_MARK, start + 1)
        if (end < 0) {
            out.delete(start, start + 1)
            break
        }
        out.replace(start, start + 1, CODE_PADDING)
        out.replace(end, end + 1, CODE_PADDING)
        for (padding in listOf(start, end)) {
            out.setSpan(RelativeSizeSpan(0.5f), padding, padding + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        out.setSpan(InlineCodeSpan(), start, end + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        start = out.indexOf(CODE_MARK, end + 1)
    }
    return out
}

private class InlineCodeSpan

/** Draws the box of inline code itself: a background span can have no border or round corners, and one that can does not wrap. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
internal class MessageTextView(
    context: Context,
) : TextView(context) {
    private val density = resources.displayMetrics.density
    private val radius = 4 * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density
        }

    fun setCodeColors(
        background: Int,
        outline: Int,
    ) {
        if (fill.color == background && border.color == outline) return
        fill.color = background
        border.color = outline
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        drawInlineCode(canvas)
        super.onDraw(canvas)
    }

    private fun drawInlineCode(canvas: Canvas) {
        val spanned = text as? Spanned ?: return
        val layout = layout ?: return
        val inset = border.strokeWidth / 2
        for (span in spanned.getSpans(0, spanned.length, InlineCodeSpan::class.java)) {
            val start = spanned.getSpanStart(span)
            val end = spanned.getSpanEnd(span)
            val firstLine = layout.getLineForOffset(start)
            val lastLine = layout.getLineForOffset(end)
            for (line in firstLine..lastLine) {
                val from = if (line == firstLine) layout.getPrimaryHorizontal(start) else layout.getLineLeft(line)
                val to = if (line == lastLine) layout.getPrimaryHorizontal(end) else layout.getLineRight(line)
                if (from == to) continue
                // From the baseline: the line's own height also holds the line spacing and paragraph gap.
                val baseline = layout.getLineBaseline(line)
                val lineLeft = minOf(from, to)
                val lineRight = maxOf(from, to)
                // Where the code wraps, the box runs past the clip, so its border stays open there.
                val isRtl = layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
                val openLeft = line != (if (isRtl) lastLine else firstLine)
                val openRight = line != (if (isRtl) firstLine else lastLine)
                val left = if (openLeft) lineLeft - 2 * radius else lineLeft + inset
                val right = if (openRight) lineRight + 2 * radius else lineRight - inset
                val top = (baseline + paint.fontMetrics.ascent).coerceAtLeast(inset)
                val bottom = baseline + paint.fontMetrics.descent
                canvas.withClip(lineLeft, 0f, lineRight, height.toFloat()) {
                    drawRoundRect(left, top, right, bottom, radius, radius, fill)
                    drawRoundRect(left, top, right, bottom, radius, radius, border)
                }
            }
        }
    }
}

private const val CODE_PADDING = "\u2005"
