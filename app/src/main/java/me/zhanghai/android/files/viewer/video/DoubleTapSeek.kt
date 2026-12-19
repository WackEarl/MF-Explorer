/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

/** Horizontal tap zones of the video player for double-tap gestures. */
enum class DoubleTapZone { LEFT, CENTER, RIGHT }

/**
 * Pure logic for double-tap seeking in the video player: left third seeks backward, right third
 * seeks forward, and center keeps the existing zoom-reset / play-pause action.
 */
object DoubleTapSeek {
    const val STEP_MS = 10_000L
    const val BURST_WINDOW_MS = 850L

    private const val LEFT_ZONE_END = 1f / 3f
    private const val RIGHT_ZONE_START = 2f / 3f

    fun zone(x: Float, viewWidth: Float): DoubleTapZone {
        if (viewWidth <= 0f) {
            return DoubleTapZone.CENTER
        }
        return when {
            x < viewWidth * LEFT_ZONE_END -> DoubleTapZone.LEFT
            x > viewWidth * RIGHT_ZONE_START -> DoubleTapZone.RIGHT
            else -> DoubleTapZone.CENTER
        }
    }

    fun stepMs(zone: DoubleTapZone): Long =
        when (zone) {
            DoubleTapZone.LEFT -> -STEP_MS
            DoubleTapZone.RIGHT -> STEP_MS
            DoubleTapZone.CENTER -> 0L
        }

    /**
     * Target position after applying [deltaMs] to [currentPositionMs], clamped to `0..durationMs`.
     * Returns `null` when [durationMs] is unknown or non-positive.
     */
    fun targetPosition(currentPositionMs: Long, deltaMs: Long, durationMs: Long): Long? {
        if (durationMs <= 0L) {
            return null
        }
        return (currentPositionMs + deltaMs).coerceIn(0L, durationMs)
    }
}

/**
 * Accumulates rapid consecutive seek taps on the same side so repeated taps sum up
 * (`+10 s`, `+20 s`, `+30 s`, ...).
 */
class DoubleTapSeekAccumulator(
    private val burstWindowMs: Long = DoubleTapSeek.BURST_WINDOW_MS
) {
    var activeZone: DoubleTapZone? = null
        private set

    var accumulatedMs: Long = 0L
        private set

    private var lastTapMs: Long = 0L

    fun isBurstActive(zone: DoubleTapZone, nowMs: Long): Boolean =
        zone != DoubleTapZone.CENTER &&
            activeZone == zone &&
            nowMs >= lastTapMs &&
            nowMs - lastTapMs <= burstWindowMs

    fun onSeekTap(zone: DoubleTapZone, nowMs: Long): Long {
        val step = DoubleTapSeek.stepMs(zone)
        if (step == 0L) {
            reset()
            return 0L
        }
        accumulatedMs = if (isBurstActive(zone, nowMs)) {
            accumulatedMs + step
        } else {
            step
        }
        activeZone = zone
        lastTapMs = nowMs
        return accumulatedMs
    }

    fun reset() {
        activeZone = null
        accumulatedMs = 0L
        lastTapMs = 0L
    }
}
