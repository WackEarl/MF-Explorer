/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.Context
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlin.math.abs

/**
 * Holds the video and turns touches on it into the gestures of the player.
 *
 * - A single tap, a center double tap, and left/right double-tap seeks are reported to the
 *   [Listener]. Consecutive taps on the same side within the seek burst window sum up.
 * - Two fingers zoom around the pinch point and pan the video, limited to the edges of the video.
 *   The math is in [VideoZoomMath]. Zooming back out to the fit resets the zoom.
 * - One finger swipes are reported as a [SwipeAction] with the distance moved so far. The
 *   listener decides what a swipe does, the layout only decides which axis it follows.
 */
@OptIn(UnstableApi::class)
class VideoGestureLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {
    interface Listener {
        fun onTap()

        fun onDoubleTap()

        /**
         * A double tap, or a quick further tap, on the left or the right zone asks for a seek of
         * [stepMs]. Returns how far the position really moved, 0 at the start or the end.
         */
        fun onSeekStep(zone: DoubleTapZone, stepMs: Long): Long

        /** The seeks of the current burst on [zone] moved the position by [totalMs] in all. */
        fun onSeekBurst(zone: DoubleTapZone, totalMs: Long)

        /** A swipe was recognized. */
        fun onSwipeStart(action: SwipeAction)

        /** [dx] and [dy] are the distance from where the finger went down. */
        fun onSwipe(action: SwipeAction, dx: Float, dy: Float)

        /** The finger was lifted, or the gesture was cancelled by a second finger. */
        fun onSwipeEnd(action: SwipeAction, cancelled: Boolean)

        /** The zoom changed. */
        fun onZoomChanged(zoom: VideoZoom)
    }

    var listener: Listener? = null

    init {
        // A node that a screen reader can focus and click, which toggles the controls.
        isClickable = true
        isFocusable = true
    }

    var zoom: VideoZoom = VideoZoom.FIT
        private set

    /** Whether zooming and panning are on. They are off while the video is not shown. */
    var isZoomEnabled = true

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val seekAccumulator = DoubleTapSeekAccumulator()
    private var burstConsumedSingleTap = false

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!multiTouch) {
                    val zone = DoubleTapSeek.zone(e.x, width.toFloat())
                    if (seekAccumulator.isBurstActive(zone, e.eventTime)) {
                        burstConsumedSingleTap = true
                        seek(zone, e.eventTime)
                        return true
                    }
                }
                burstConsumedSingleTap = false
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (burstConsumedSingleTap) {
                    burstConsumedSingleTap = false
                    return true
                }
                seekAccumulator.reset()
                performClick()
                return true
            }

            // The second tap counts when its finger is lifted, not when it comes down: the
            // second finger of a pinch may come down right after a tap, and must not seek.
            override fun onDoubleTap(e: MotionEvent): Boolean = true

            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                if (e.actionMasked != MotionEvent.ACTION_UP || multiTouch) {
                    return true
                }
                val zone = DoubleTapSeek.zone(e.x, width.toFloat())
                if (zone == DoubleTapZone.CENTER) {
                    seekAccumulator.reset()
                    listener?.onDoubleTap()
                } else {
                    seek(zone, e.eventTime)
                }
                return true
            }
        }
    )

    private fun seek(zone: DoubleTapZone, timeMs: Long) {
        val listener = listener ?: return
        val applied = listener.onSeekStep(zone, DoubleTapSeek.stepMs(zone))
        listener.onSeekBurst(zone, seekAccumulator.onSeekTap(zone, timeMs, applied))
    }

    private fun resetTaps() {
        seekAccumulator.reset()
        burstConsumedSingleTap = false
    }

    private val scaleGestureDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!isZoomEnabled) {
                    return false
                }
                // Pan is applied from the center of the fingers in onTouchEvent(), because this
                // detector only starts after the distance between the fingers changed.
                applyPinch(
                    detector.scaleFactor, detector.focusX - width / 2f,
                    detector.focusY - height / 2f, 0f, 0f
                )
                return true
            }
        }
    )

    private var downX = 0f
    private var downY = 0f
    private var swipeAction = SwipeAction.NONE
    private var multiTouch = false
    private var lastCenterX = 0f
    private var lastCenterY = 0f

    /** The surface that shows the video, which is what gets scaled and moved. */
    private val videoSurface: View?
        get() = (getChildAt(0) as? PlayerView)?.videoSurfaceView

    override fun onFinishInflate() {
        super.onFinishInflate()
        ensureUnclippedSurfaceParents()
    }

    /**
     * Media3 places [videoSurface] inside an AspectRatioFrameLayout sized to the letterboxed video,
     * and that frame inside PlayerView. A view is clipped to its own bounds when its parent clips
     * its children, so clipping is disabled on every parent of the surface below this layout:
     * on the frame for the surface, and on PlayerView for the frame. This layout keeps clipping
     * its children, which limits a zoomed video to the player area.
     */
    private fun ensureUnclippedSurfaceParents() {
        var parent = videoSurface?.parent as? ViewGroup
        while (parent != null && parent !== this) {
            parent.clipChildren = false
            parent.clipToPadding = false
            parent = parent.parent as? ViewGroup
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)
        scaleGestureDetector.onTouchEvent(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                swipeAction = SwipeAction.NONE
                multiTouch = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                resetTaps()
                endSwipe(cancelled = true)
                updateCenter(event, excludedIndex = -1)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // The center jumps when a finger leaves. Start over from the remaining ones.
                updateCenter(event, excludedIndex = event.actionIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    panWithFingers(event)
                } else if (!multiTouch) {
                    swipe(event)
                }
            }
            MotionEvent.ACTION_UP -> endSwipe(cancelled = false)
            MotionEvent.ACTION_CANCEL -> {
                resetTaps()
                multiTouch = false
                endSwipe(cancelled = true)
            }
        }
        return true
    }

    // A tap and the click of an accessibility service both end up here, so each reaches the
    // listener once.
    override fun performClick(): Boolean {
        super.performClick()
        listener?.onTap()
        return true
    }

    private fun swipe(event: MotionEvent) {
        val dx = event.x - downX
        val dy = event.y - downY
        if (swipeAction == SwipeAction.NONE) {
            swipeAction = SwipeGesture.decide(downX, width.toFloat(), dx, dy, touchSlop)
            if (swipeAction != SwipeAction.NONE) {
                resetTaps()
                listener?.onSwipeStart(swipeAction)
            }
        }
        if (swipeAction != SwipeAction.NONE) {
            listener?.onSwipe(swipeAction, dx, dy)
        }
    }

    private fun endSwipe(cancelled: Boolean) {
        val action = swipeAction
        swipeAction = SwipeAction.NONE
        if (action != SwipeAction.NONE) {
            listener?.onSwipeEnd(action, cancelled)
        }
    }

    private fun updateCenter(event: MotionEvent, excludedIndex: Int) {
        var x = 0f
        var y = 0f
        var count = 0
        for (index in 0 until event.pointerCount) {
            if (index == excludedIndex) {
                continue
            }
            x += event.getX(index)
            y += event.getY(index)
            count++
        }
        if (count > 0) {
            lastCenterX = x / count
            lastCenterY = y / count
        }
    }

    private fun panWithFingers(event: MotionEvent) {
        var x = 0f
        var y = 0f
        for (index in 0 until event.pointerCount) {
            x += event.getX(index)
            y += event.getY(index)
        }
        x /= event.pointerCount
        y /= event.pointerCount
        val dx = x - lastCenterX
        val dy = y - lastCenterY
        lastCenterX = x
        lastCenterY = y
        if (isZoomEnabled && (abs(dx) > 0f || abs(dy) > 0f) && zoom.isZoomed) {
            applyPinch(1f, x - width / 2f, y - height / 2f, dx, dy)
        }
    }

    private fun applyPinch(
        scaleFactor: Float,
        focusX: Float,
        focusY: Float,
        dx: Float,
        dy: Float
    ) {
        val surface = videoSurface ?: return
        if (surface.width <= 0 || surface.height <= 0) {
            return
        }
        setZoom(
            VideoZoomMath.pinch(
                zoom, scaleFactor, focusX, focusY, dx, dy, surface.width.toFloat(),
                surface.height.toFloat(), width.toFloat(), height.toFloat()
            )
        )
    }

    private fun setZoom(newZoom: VideoZoom) {
        if (newZoom == zoom) {
            return
        }
        zoom = newZoom
        applyZoom()
        listener?.onZoomChanged(newZoom)
    }

    private fun applyZoom() {
        val surface = videoSurface ?: return
        ensureUnclippedSurfaceParents()
        surface.scaleX = zoom.scale
        surface.scaleY = zoom.scale
        surface.translationX = zoom.translationX
        surface.translationY = zoom.translationY
    }

    /** Back to the fit, for instance on a double tap or for another video. */
    fun resetZoom() {
        setZoom(VideoZoom.FIT)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val surface = videoSurface ?: return
        if (zoom.isZoomed && surface.width > 0 && surface.height > 0) {
            // After a rotation or another video size, the translation must stay inside the new
            // edges, or the video is not at its fit when the zoom is back at 1.
            val relaid = VideoZoomMath.relayout(
                zoom, surface.width.toFloat(), surface.height.toFloat(), width.toFloat(),
                height.toFloat()
            )
            if (relaid != zoom) {
                setZoom(relaid)
            }
        }
    }
}
