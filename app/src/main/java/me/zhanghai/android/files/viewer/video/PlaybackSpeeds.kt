/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import kotlin.math.abs

/**
 * The playback speeds the video player offers, from slow motion to double speed.
 */
object PlaybackSpeeds {
    val ALL: List<Float> = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    const val NORMAL = 1f

    /** The offered speed that is closest to [speed], so that a restored value is always valid. */
    fun nearest(speed: Float): Float =
        if (!speed.isFinite()) NORMAL else ALL.minByOrNull { abs(it - speed) } ?: NORMAL

    /** The label of a speed such as `0.25×` or `1×`. Locale independent on purpose. */
    fun label(speed: Float): String {
        val text = if (speed == speed.toInt().toFloat()) {
            speed.toInt().toString()
        } else {
            // Two decimals at most, without a trailing zero: 0.25, 0.5, 1.25.
            "%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.')
        }
        return "$text×"
    }
}
