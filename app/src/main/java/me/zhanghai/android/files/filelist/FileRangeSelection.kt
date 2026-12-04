/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/**
 * Inclusive list range used when a second long press extends the current file selection.
 *
 * The first long press starts selection and becomes the anchor. A later long press selects every
 * item from that anchor to the pressed item, inclusive. If the anchor is no longer in the list,
 * only the pressed item is selected.
 */
object FileRangeSelection {
    const val NO_POSITION = -1

    fun indices(itemCount: Int, anchorIndex: Int, targetIndex: Int): IntRange? {
        if (itemCount <= 0 || targetIndex !in 0 until itemCount) {
            return null
        }
        if (anchorIndex !in 0 until itemCount) {
            return targetIndex..targetIndex
        }
        return minOf(anchorIndex, targetIndex)..maxOf(anchorIndex, targetIndex)
    }
}
