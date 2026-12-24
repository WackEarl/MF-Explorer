/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfZoomTest {
    private val delta = 1e-4f

    // Portrait 1080 px wide fits the page at zoom 1.8; landscape 2400 px wide at 4.0.
    private val initialPerWidth = PdfZoom.perWidth(1.8f, 1080)

    @Test
    fun zoomWithInitialZoomOfOtherWidthIsStillOne() {
        assertEquals(1f, PdfZoom.relative(4.0f, 2400, initialPerWidth), delta)
    }

    @Test
    fun sameRelativeZoomSavedInLandscapeRestoresTheSameInPortrait() {
        val relative = PdfZoom.relative(4.0f, 2400, initialPerWidth)
        assertEquals(1.8f, PdfZoom.zoomFor(relative, initialPerWidth, 1080), delta)
    }

    @Test
    fun zoomedInLandscapeRestoresProportionallyInPortrait() {
        val relative = PdfZoom.relative(6.0f, 2400, initialPerWidth)
        assertEquals(1.5f, relative, delta)
        assertEquals(2.7f, PdfZoom.zoomFor(relative, initialPerWidth, 1080), delta)
    }

    @Test
    fun roundTripIsStableAtOneWidth() {
        val relative = PdfZoom.relative(3.3f, 1080, initialPerWidth)
        assertEquals(3.3f, PdfZoom.zoomFor(relative, initialPerWidth, 1080), delta)
    }

    @Test
    fun zeroWidthGivesNoZoom() {
        assertEquals(0f, PdfZoom.perWidth(2f, 0), 0f)
    }
}
