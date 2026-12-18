/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

/**
 * The zoom of the video: a scale around the center of the video surface and a translation of it.
 * [scale] is 1 when the video fits the view and the translation is then 0.
 */
data class VideoZoom(
    val scale: Float = 1f,
    val translationX: Float = 0f,
    val translationY: Float = 0f
) {
    val isZoomed: Boolean
        get() = scale > 1f

    companion object {
        val FIT = VideoZoom()
    }
}

/**
 * The math of the pinch zoom with pan. The video is zoomed around the pinch point, so the point of
 * the video under the fingers stays under them, two fingers moving together pan the video, the
 * pan is limited to the edges of the video, and zooming back out to the fit resets everything.
 *
 * The logic is taken from the pinch zoom of the Player fork (`Utils.pivotTranslation` and
 * `Utils.clampTranslation` in `WackEarl/Player`, public domain) and kept free of Android types.
 * Coordinates of a focus point are relative to the center of the view, because the surface scales
 * around its center.
 */
object VideoZoomMath {
    const val MIN_SCALE = 1f
    const val MAX_SCALE = 8f

    /** Below this, a scale counts as the fit. It avoids a video that never quite resets. */
    private const val FIT_EPSILON = 0.01f

    fun normalizeScale(scale: Float): Float = scale.coerceIn(MIN_SCALE, MAX_SCALE)

    /**
     * The translation along one axis that keeps the content point under [focus] where it is when
     * the scale changes from [oldScale] to [newScale].
     */
    fun pivotTranslation(
        translation: Float,
        focus: Float,
        oldScale: Float,
        newScale: Float
    ): Float =
        if (oldScale <= 0f) translation else focus - (newScale / oldScale) * (focus - translation)

    /**
     * Limits the translation along one axis so that the scaled content never leaves a gap at the
     * edges of the view. If the scaled content is not larger than the view along this axis, it
     * cannot be moved.
     */
    fun clampTranslation(translation: Float, scaledContentSize: Float, viewSize: Float): Float {
        val max = ((scaledContentSize - viewSize) / 2f).coerceAtLeast(0f)
        return translation.coerceIn(-max, max)
    }

    /**
     * One step of a pinch gesture.
     *
     * @param zoom the zoom before the step
     * @param scaleFactor the factor of the pinch since the last step, 1 for a pure pan
     * @param focusX the pinch point, relative to the center of the view
     * @param focusY the pinch point, relative to the center of the view
     * @param focusDx how far the pinch point moved since the last step, for the two finger pan
     * @param focusDy how far the pinch point moved since the last step, for the two finger pan
     * @param contentWidth the width of the video surface at the fit, that is without zoom
     * @param contentHeight the height of the video surface at the fit
     * @param viewWidth the width of the view
     * @param viewHeight the height of the view
     */
    fun pinch(
        zoom: VideoZoom,
        scaleFactor: Float,
        focusX: Float,
        focusY: Float,
        focusDx: Float,
        focusDy: Float,
        contentWidth: Float,
        contentHeight: Float,
        viewWidth: Float,
        viewHeight: Float
    ): VideoZoom {
        val newScale = normalizeScale(zoom.scale * scaleFactor)
        if (newScale - MIN_SCALE < FIT_EPSILON) {
            return VideoZoom.FIT
        }
        val x = pivotTranslation(zoom.translationX, focusX, zoom.scale, newScale) + focusDx
        val y = pivotTranslation(zoom.translationY, focusY, zoom.scale, newScale) + focusDy
        return VideoZoom(
            newScale,
            clampTranslation(x, contentWidth * newScale, viewWidth),
            clampTranslation(y, contentHeight * newScale, viewHeight)
        )
    }

    /**
     * The zoom after the content or the view changed size, for instance after a rotation: the
     * translation has to stay inside the new edges.
     */
    fun relayout(
        zoom: VideoZoom,
        contentWidth: Float,
        contentHeight: Float,
        viewWidth: Float,
        viewHeight: Float
    ): VideoZoom =
        if (!zoom.isZoomed) {
            VideoZoom.FIT
        } else {
            zoom.copy(
                translationX = clampTranslation(
                    zoom.translationX, contentWidth * zoom.scale, viewWidth
                ),
                translationY = clampTranslation(
                    zoom.translationY, contentHeight * zoom.scale, viewHeight
                )
            )
        }
}
