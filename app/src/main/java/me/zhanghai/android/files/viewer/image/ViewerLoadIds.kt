/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java.util.concurrent.atomic.AtomicInteger

/** Running numbers of viewer loads, for the viewer debug log. Numbers only, no path. */
internal object ViewerLoadIds {
    private val nextId = AtomicInteger(1)

    fun next(): Int = nextId.getAndIncrement()
}
