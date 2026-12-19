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
     * The position after a seek of [deltaMs] from [currentPositionMs], or null if the seek would
     * not move the position, so that nothing is sent to the player at the start or the end.
     *
     * With a known [durationMs] the target is kept inside 0..durationMs. With an unknown duration
     * (C.TIME_UNSET or any value that is not positive) the end is unknown, so only seeking back is
     * possible, down to 0.
     */
    fun targetPosition(currentPositionMs: Long, deltaMs: Long, durationMs: Long): Long? {
        val position = currentPositionMs.coerceAtLeast(0L)
        val target = if (durationMs > 0L) {
            (position + deltaMs).coerceIn(0L, maxOf(durationMs, position))
        } else if (deltaMs < 0L) {
            (position + deltaMs).coerceAtLeast(0L)
        } else {
            position
        }
        return target.takeIf { it != position }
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

    /**
     * Counts a seek tap on [zone] that moved the position by [appliedMs], which is less than a step
     * or 0 at the start or the end. Returns the sum of the burst, which is what the overlay shows.
     */
    fun onSeekTap(zone: DoubleTapZone, nowMs: Long, appliedMs: Long): Long {
        if (zone == DoubleTapZone.CENTER) {
            reset()
            return 0L
        }
        accumulatedMs = if (isBurstActive(zone, nowMs)) {
            accumulatedMs + appliedMs
        } else {
            appliedMs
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
