/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import me.zhanghai.android.files.databinding.ImageViewerItemBinding

/**
 * Ends the running animation of the error text, and with [includingRoot] that of the page. A
 * running ViewPropertyAnimator marks the view as having transient state, and RecyclerView does
 * not recycle a holder with transient state.
 */
internal fun ImageViewerItemBinding.cancelAnimations(includingRoot: Boolean = false) {
    errorText.animate().cancel()
    if (includingRoot) {
        root.animate().cancel()
    }
}
