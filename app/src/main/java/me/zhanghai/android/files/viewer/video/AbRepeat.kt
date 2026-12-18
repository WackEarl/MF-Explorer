/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

/**
 * The A-B repeat of the video player: the user marks a start (A) and an end (B) and playback then
 * jumps back from B to A. This is plain state without any Android type, so that it can be tested
 * on the JVM.
 *
 * One button drives it, see [onButton]: the first press sets A, the second sets B and starts the
 * repeat, the third clears both again.
 */
class AbRepeat {
    var a: Long? = null
        private set
    var b: Long? = null
        private set

    val phase: Phase
        get() = when {
            a == null -> Phase.OFF
            b == null -> Phase.A_SET
            else -> Phase.ACTIVE
        }

    val isActive: Boolean
        get() = phase == Phase.ACTIVE

    enum class Phase { OFF, A_SET, ACTIVE }

    /**
     * Handles a press of the A-B button at [positionMs] and returns whether the press changed
     * anything. A press that would put B at or before A (less than [MIN_LENGTH_MS] after it) is
     * refused and keeps A, so that a double tap does not produce an empty range.
     */
    fun onButton(positionMs: Long): Boolean =
        when (phase) {
            Phase.OFF -> {
                a = positionMs.coerceAtLeast(0)
                true
            }
            Phase.A_SET -> setB(positionMs)
            Phase.ACTIVE -> {
                clear()
                true
            }
        }

    private fun setB(positionMs: Long): Boolean {
        val a = a ?: return false
        if (positionMs < a + MIN_LENGTH_MS) {
            return false
        }
        b = positionMs
        return true
    }

    fun clear() {
        a = null
        b = null
    }

    /**
     * Restores a state that was saved earlier. A pair that is not a valid range is dropped
     * instead of resulting in a repeat that jumps all the time.
     */
    fun restore(a: Long?, b: Long?) {
        clear()
        if (a == null || a < 0) {
            return
        }
        this.a = a
        if (b != null && b >= a + MIN_LENGTH_MS) {
            this.b = b
        }
    }

    /**
     * The position to jump to for the current playback [positionMs], or `null` if playback may
     * go on. While the repeat is active, playback is held inside the range: reaching or passing
     * B jumps back to A. [ended] is true once the player reached the end of the media, which
     * covers a B at the very end that the position never reaches.
     */
    fun seekTarget(positionMs: Long, ended: Boolean = false): Long? {
        val a = a ?: return null
        val b = b ?: return null
        return if (ended || positionMs >= b) a else null
    }

    /**
     * A and B may lie behind the end of a media that turned out shorter, e.g. after another file
     * was loaded. Returns whether the range had to be dropped.
     */
    fun dropIfBeyond(durationMs: Long): Boolean {
        val a = a ?: return false
        if (durationMs <= 0) {
            return false
        }
        if (a >= durationMs || (b ?: 0) > durationMs) {
            clear()
            return true
        }
        return false
    }

    companion object {
        const val MIN_LENGTH_MS = 500L
    }
}
