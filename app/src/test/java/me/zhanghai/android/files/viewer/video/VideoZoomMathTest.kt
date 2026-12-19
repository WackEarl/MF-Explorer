/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoZoomMathTest {
    // A 1000 x 500 view that shows a 1000 x 500 video at its fit.
    private val viewW = 1000f
    private val viewH = 500f
    private val contentW = 1000f
    private val contentH = 500f

    private fun pinch(
        zoom: VideoZoom,
        factor: Float,
        focusX: Float = 0f,
        focusY: Float = 0f,
        dx: Float = 0f,
        dy: Float = 0f
    ) = VideoZoomMath.pinch(
        zoom, factor, focusX, focusY, dx, dy, contentW, contentH, viewW, viewH
    )

    /** The point of the content, in unscaled coordinates from its center, at a view point. */
    private fun contentPointAt(zoom: VideoZoom, viewPoint: Float, translation: Float): Float =
        (viewPoint - translation) / zoom.scale

    @Test
    fun pivotKeepsTheContentPointUnderTheFocus() {
        val focus = 300f
        val newT = VideoZoomMath.pivotTranslation(0f, focus, 1f, 2f)

        // The point of the content under the focus before: focus / 1. After: (focus - t) / 2.
        assertEquals(focus / 1f, (focus - newT) / 2f, 0.001f)
        assertEquals(-300f, newT, 0.001f)
    }

    @Test
    fun pivotAtTheCenterDoesNotMoveTheContent() {
        assertEquals(0f, VideoZoomMath.pivotTranslation(0f, 0f, 1f, 3f), 0.001f)
    }

    @Test
    fun pivotKeepsAPointOverSeveralSteps() {
        var zoom = VideoZoom()
        val focusX = 250f
        val before = contentPointAt(zoom, focusX, zoom.translationX)

        for (i in 1..5) {
            zoom = pinch(zoom, 1.2f, focusX = focusX)
        }

        // The clamp may hold the content back at an edge, so only check when it did not.
        assertEquals(before, contentPointAt(zoom, focusX, zoom.translationX), 0.5f)
    }

    @Test
    fun pivotWithZeroOldScaleKeepsTheTranslation() {
        assertEquals(42f, VideoZoomMath.pivotTranslation(42f, 10f, 0f, 2f), 0f)
    }

    @Test
    fun clampLimitsToHalfTheOverhang() {
        // Content 2000 wide in a 1000 view: 500 to each side.
        assertEquals(500f, VideoZoomMath.clampTranslation(900f, 2000f, 1000f), 0f)
        assertEquals(-500f, VideoZoomMath.clampTranslation(-900f, 2000f, 1000f), 0f)
        assertEquals(120f, VideoZoomMath.clampTranslation(120f, 2000f, 1000f), 0f)
    }

    @Test
    fun contentNotLargerThanTheViewCannotMove() {
        assertEquals(0f, VideoZoomMath.clampTranslation(80f, 800f, 1000f), 0f)
        assertEquals(0f, VideoZoomMath.clampTranslation(-80f, 1000f, 1000f), 0f)
    }

    @Test
    fun pinchOutFromFitZoomsAroundThePoint() {
        val zoom = pinch(VideoZoom.FIT, 2f, focusX = 400f, focusY = 100f)

        assertEquals(2f, zoom.scale, 0.001f)
        // Pivot: 400 - 2 * 400 = -400 for x, 100 - 2 * 100 = -100 for y, inside the clamp
        // of 500 and 250.
        assertEquals(-400f, zoom.translationX, 0.001f)
        assertEquals(-100f, zoom.translationY, 0.001f)
        assertTrue(zoom.isZoomed)
    }

    @Test
    fun zoomIsLimitedToTheMaximum() {
        var zoom = VideoZoom.FIT
        repeat(20) { zoom = pinch(zoom, 2f) }

        assertEquals(VideoZoomMath.MAX_SCALE, zoom.scale, 0.0001f)
    }

    @Test
    fun zoomCannotGoBelowTheFit() {
        val zoom = pinch(VideoZoom.FIT, 0.5f, focusX = 300f)

        assertEquals(VideoZoom.FIT, zoom)
    }

    @Test
    fun zoomingBackOutToTheFitResetsScaleAndTranslation() {
        var zoom = pinch(VideoZoom.FIT, 3f, focusX = 400f, focusY = 100f)
        assertTrue(zoom.isZoomed)
        assertTrue(zoom.translationX != 0f)

        zoom = pinch(zoom, 0.1f, focusX = 400f, focusY = 100f)

        assertEquals(VideoZoom.FIT, zoom)
        assertFalse(zoom.isZoomed)
    }

    @Test
    fun zoomJustAboveTheFitCountsAsTheFit() {
        val zoom = pinch(VideoZoom.FIT, 1.005f, focusX = 300f)

        assertEquals(VideoZoom.FIT, zoom)
    }

    @Test
    fun panFollowsTheFingersButStaysInsideTheEdges() {
        val zoomed = pinch(VideoZoom.FIT, 2f)
        // At 2x a 1000 x 500 content overhangs by 500 and 250 to each side.
        assertEquals(0f, zoomed.translationX, 0.001f)

        val moved = pinch(zoomed, 1f, dx = 120f, dy = -40f)
        assertEquals(120f, moved.translationX, 0.001f)
        assertEquals(-40f, moved.translationY, 0.001f)

        val far = pinch(moved, 1f, dx = 5000f, dy = -5000f)
        assertEquals(500f, far.translationX, 0.001f)
        assertEquals(-250f, far.translationY, 0.001f)
        assertEquals(2f, far.scale, 0.001f)
    }

    @Test
    fun panAcrossTheShortAxisIsLockedWhenTheContentFitsThere() {
        // A tall video in a wide view: 300 wide, 500 high, in a 1000 x 500 view.
        val zoom = VideoZoomMath.pinch(
            VideoZoom.FIT, 2f, 0f, 0f, 0f, 0f, 300f, 500f, viewW, viewH
        )
        val moved = VideoZoomMath.pinch(zoom, 1f, 0f, 0f, 200f, 100f, 300f, 500f, viewW, viewH)

        // 300 * 2 = 600 is narrower than the view: no pan along x. 500 * 2 = 1000 overhangs.
        assertEquals(0f, moved.translationX, 0f)
        assertEquals(100f, moved.translationY, 0.001f)
    }

    @Test
    fun relayoutPullsTheTranslationInsideTheNewEdges() {
        val zoom = VideoZoom(scale = 2f, translationX = 500f, translationY = 250f)

        // After a rotation the content is narrower: 800 x 400 content in a 1000 x 500 view.
        val relaid = VideoZoomMath.relayout(zoom, 800f, 400f, viewW, viewH)

        assertEquals(300f, relaid.translationX, 0.001f)
        assertEquals(150f, relaid.translationY, 0.001f)
        assertEquals(2f, relaid.scale, 0f)
    }

    @Test
    fun relayoutOfTheFitStaysTheFit() {
        assertEquals(
            VideoZoom.FIT, VideoZoomMath.relayout(VideoZoom.FIT, 800f, 400f, viewW, viewH)
        )
    }

    @Test
    fun normalizeScaleKeepsTheRange() {
        assertEquals(1f, VideoZoomMath.normalizeScale(0.2f), 0f)
        assertEquals(3f, VideoZoomMath.normalizeScale(3f), 0f)
        assertEquals(VideoZoomMath.MAX_SCALE, VideoZoomMath.normalizeScale(99f), 0f)
    }
    @Test
    fun letterboxedVideoZoomsIntoFullScreenAndPansWithinScreenBounds() {
        // 16:9 video (1080 x 608) letterboxed in a 1080 x 2400 portrait screen.
        val screenW = 1080f
        val screenH = 2400f
        val videoW = 1080f
        val videoH = 608f

        // At 2x zoom: scaled video is 2160 x 1216 (expands into letterbox bars, still < 2400 high).
        val zoom2x = VideoZoomMath.pinch(
            VideoZoom.FIT, 2f, 0f, 0f, 0f, 0f, videoW, videoH, screenW, screenH
        )
        val panned2x = VideoZoomMath.pinch(
            zoom2x, 1f, 0f, 0f, 1000f, 1000f, videoW, videoH, screenW, screenH
        )
        assertEquals(540f, panned2x.translationX, 0.001f)
        assertEquals(0f, panned2x.translationY, 0.001f)

        // At 4x zoom: scaled video is 4320 x 2432 (fills entire 1080 x 2400 screen with 16px Y pan).
        val zoom4x = VideoZoomMath.pinch(
            zoom2x, 2f, 0f, 0f, 0f, 0f, videoW, videoH, screenW, screenH
        )
        val panned4x = VideoZoomMath.pinch(
            zoom4x, 1f, 0f, 0f, -5000f, 5000f, videoW, videoH, screenW, screenH
        )
        assertEquals(-1620f, panned4x.translationX, 0.001f)
        assertEquals(16f, panned4x.translationY, 0.001f)
    }
}
