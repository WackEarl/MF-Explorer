/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import androidx.appcompat.app.ActionBar
import me.zhanghai.android.files.R

/**
 * The 1-based page number typed into the go-to-page field, or `null` if [input] is not a whole
 * number from 1 to [pageCount]. Empty text, `0`, a number beyond [pageCount] or beyond the range
 * of [Int], a minus sign and text are all invalid.
 */
internal fun parsePageNumber(input: CharSequence?, pageCount: Int): Int? =
    input?.toString()?.trim()?.toIntOrNull()?.takeIf { it in 1..pageCount }

/**
 * The 0-based page that is at the vertical centre of a view [viewHeight] tall, or `null` without
 * pages. [pages], [tops] and [bottoms] are parallel: a visible page and where it lies in the view.
 * The page that covers the centre wins; if none does, the one nearest to it, the lower page on a
 * tie. The first visible page is no good for this: after a jump to a page the view can leave a
 * strip of the page before at its top, which would make the indicator name that page instead.
 */
internal fun pageAtViewCenter(
    pages: IntArray,
    tops: FloatArray,
    bottoms: FloatArray,
    viewHeight: Float
): Int? {
    val center = viewHeight / 2f
    var best: Int? = null
    var bestDistance = Float.MAX_VALUE
    for (i in pages.indices) {
        val distance = maxOf(tops[i] - center, center - bottoms[i], 0f)
        if (distance < bestDistance || (distance == bestDistance && pages[i] < (best ?: Int.MAX_VALUE))) {
            best = pages[i]
            bestDistance = distance
        }
    }
    return best
}

/** The toolbar subtitle for the 0-based [page], which is kept within the document. */
internal fun Context.pdfPageIndicator(page: Int, pageCount: Int): String =
    getString(
        R.string.pdf_viewer_page_indicator_format,
        page.coerceIn(0, (pageCount - 1).coerceAtLeast(0)) + 1,
        pageCount
    )

/**
 * Shows "Page x of y" as the subtitle once the document is loaded ([pageCount] above zero), and no
 * subtitle before. A scroll gesture reports the viewport continuously, so the bar is only touched
 * when the text changes.
 */
internal fun ActionBar.setPdfPageIndicator(context: Context, page: Int, pageCount: Int) {
    val text = if (pageCount > 0) context.pdfPageIndicator(page, pageCount) else null
    if (subtitle?.toString() != text) {
        subtitle = text
    }
}
