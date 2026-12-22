package com.squads.app.ui.chats

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.LeadingMarginSpan
import com.squads.app.data.LIST_NUMBER_MARK

private val NUMBER_PREFIX = Regex("^(\\d+)\\.$LIST_NUMBER_MARK")

// Html.fromHtml draws every list item with a small bullet and no indent for wrapped lines.
// Each item gets a margin as wide as its marker instead: its number, or a bullet.
internal fun Spanned.withListMarkers(markerWidthPx: Int): Spanned {
    val bullets = getSpans(0, length, BulletSpan::class.java)
    if (bullets.isEmpty()) return this
    val out = SpannableStringBuilder(this)
    // From the end, so removing a number prefix does not move the items still to do.
    for (bullet in bullets.sortedByDescending { out.getSpanStart(it) }) {
        val start = out.getSpanStart(bullet)
        val end = out.getSpanEnd(bullet)
        val flags = out.getSpanFlags(bullet)
        out.removeSpan(bullet)
        val prefix = NUMBER_PREFIX.find(out.subSequence(start, end))
        val marker = prefix?.let { "${it.groupValues[1]}." } ?: "•"
        if (prefix != null) out.delete(start, start + prefix.value.length)
        out.setSpan(ListMarkerSpan(marker, markerWidthPx), start, end - (prefix?.value?.length ?: 0), flags)
    }
    return out
}

private class ListMarkerSpan(
    private val marker: String,
    private val widthPx: Int,
) : LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean): Int = widthPx

    override fun drawLeadingMargin(
        c: Canvas,
        p: Paint,
        x: Int,
        dir: Int,
        top: Int,
        baseline: Int,
        bottom: Int,
        text: CharSequence,
        start: Int,
        end: Int,
        first: Boolean,
        layout: Layout?,
    ) {
        val spanned = text as? Spanned ?: return
        // Only on the item's first line: wrapped lines keep the indent without a marker.
        if (start != spanned.getSpanStart(this)) return
        val left = if (dir > 0) x.toFloat() else x - widthPx.toFloat()
        c.drawText(marker, left, baseline.toFloat(), p)
    }
}
