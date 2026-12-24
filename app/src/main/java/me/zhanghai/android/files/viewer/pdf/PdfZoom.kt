/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

/**
 * Width-neutral zoom arithmetic. The PDF library scales its zoom with the width of the view (a fit
 * to width is a bigger zoom in landscape), so a zoom is only comparable across a rotation once it
 * is divided by the view width.
 */
internal object PdfZoom {
    /** The zoom per pixel of view width. */
    fun perWidth(zoom: Float, viewWidth: Int): Float =
        if (viewWidth > 0) zoom / viewWidth else 0f

    /** The zoom relative to the initial one, which is given per pixel of view width. */
    fun relative(zoom: Float, viewWidth: Int, initialPerWidth: Float): Float =
        perWidth(zoom, viewWidth) / initialPerWidth

    /** The zoom for a view of [viewWidth] that shows [relative] of the initial zoom. */
    fun zoomFor(relative: Float, initialPerWidth: Float, viewWidth: Int): Float =
        relative * initialPerWidth * viewWidth
}
