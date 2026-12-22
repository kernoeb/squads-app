package com.squads.app.ui.chats

import android.text.Spannable
import android.text.Spanned

// Margins are drawn in priority order, from the left edge. Html.fromHtml adds an inner span
// before the outer one around it, so each span gets a priority that puts outer ones first.
internal fun Spannable.drawOuterFirst(
    spans: List<Any>,
    basePriority: Int,
) {
    val ranges = spans.associateWith { getSpanStart(it) to getSpanEnd(it) }
    for (span in spans) {
        val (start, end) = ranges.getValue(span)
        val depth = spans.count { it !== span && ranges.getValue(it).let { (s, e) -> s <= start && e >= end } }
        val priority = (basePriority - depth).coerceIn(0, 255)
        val flags = (getSpanFlags(span) and Spanned.SPAN_PRIORITY.inv()) or (priority shl Spanned.SPAN_PRIORITY_SHIFT)
        setSpan(span, start, end, flags)
    }
}

internal fun Spanned.nestingDepth(
    span: Any,
    among: Array<out Any>,
): Int {
    val start = getSpanStart(span)
    val end = getSpanEnd(span)
    return among.count { it !== span && getSpanStart(it) <= start && getSpanEnd(it) >= end }
}
