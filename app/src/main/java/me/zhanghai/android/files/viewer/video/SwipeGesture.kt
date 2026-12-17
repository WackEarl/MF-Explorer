/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import kotlin.math.abs

/**
 * What a one finger swipe over the video does: a horizontal swipe seeks, a vertical swipe on the
 * left half changes the brightness and one on the right half the volume. The axis is decided once
 * per swipe, so that a swipe that is a little bit slanted does not do both.
 */
enum class SwipeAction { NONE, SEEK, BRIGHTNESS, VOLUME }

object SwipeGesture {
    /**
     * The action of a swipe that started at [startX] in a view of [viewWidth] and has moved by
     * [dx] and [dy] so far. It stays [SwipeAction.NONE] until the swipe is longer than
     * [slop] on one axis.
     */
    fun decide(
        startX: Float,
        viewWidth: Float,
        dx: Float,
        dy: Float,
        slop: Float
    ): SwipeAction {
        val ax = abs(dx)
        val ay = abs(dy)
        if (ax < slop && ay < slop) {
            return SwipeAction.NONE
        }
        return when {
            ax > ay -> SwipeAction.SEEK
            startX < viewWidth / 2f -> SwipeAction.BRIGHTNESS
            else -> SwipeAction.VOLUME
        }
    }

    /**
     * How far a horizontal swipe of [dx] seeks. A swipe over the full width seeks
     * [FULL_WIDTH_SEEK_MS], or the whole media if that is shorter, and the result keeps the
     * position inside the media.
     */
    fun seekTarget(
        startPositionMs: Long,
        dx: Float,
        viewWidth: Float,
        durationMs: Long
    ): Long {
        if (viewWidth <= 0f || durationMs <= 0) {
            return startPositionMs
        }
        val span = minOf(FULL_WIDTH_SEEK_MS, durationMs)
        val offset = (dx / viewWidth * span).toLong()
        return (startPositionMs + offset).coerceIn(0, durationMs)
    }

    /**
     * A level in `0..1` (brightness or volume) after a vertical swipe of [dy] (negative is up) in
     * a view of [viewHeight]. A swipe over the full height changes the level by 1.
     */
    fun level(startLevel: Float, dy: Float, viewHeight: Float): Float =
        if (viewHeight <= 0f) startLevel else (startLevel - dy / viewHeight).coerceIn(0f, 1f)

    const val FULL_WIDTH_SEEK_MS = 90_000L
}
