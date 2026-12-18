/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Shows and hides the status and navigation bars in sticky immersive mode: the window is laid out
 * edge to edge, and a swipe from a screen edge shows the bars only for a short time.
 *
 * This replaces SystemUiHelper with LEVEL_IMMERSIVE and FLAG_IMMERSIVE_STICKY.
 * [onVisibilityChange] is called when the bars are hidden or shown. Like SystemUiHelper in sticky
 * mode, it is not called when a swipe shows the bars only temporarily.
 */
class ImmersiveSystemUi(
    private val activity: Activity,
    private val onVisibilityChange: (visible: Boolean) -> Unit
) {
    private val window = activity.window
    private val controller = WindowCompat.getInsetsController(window, window.decorView)

    var isShowing = true
        private set

    init {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    fun show() {
        controller.show(WindowInsetsCompat.Type.systemBars())
        setShowing(true)
    }

    fun hide() {
        controller.hide(WindowInsetsCompat.Type.systemBars())
        setShowing(false)
    }

    fun toggle() {
        if (isShowing) hide() else show()
    }

    private fun setShowing(showing: Boolean) {
        if (isShowing == showing) {
            return
        }
        isShowing = showing
        onVisibilityChange(showing)
    }

    companion object {
        /** Applies the system bar insets as padding on the left, top and right of [view]. */
        fun applySystemBarInsetsToPadding(view: View) {
            val initialLeft = view.paddingLeft
            val initialTop = view.paddingTop
            val initialRight = view.paddingRight
            val initialBottom = view.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(view) { target, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
                )
                target.setPadding(
                    initialLeft + bars.left, initialTop + bars.top, initialRight + bars.right,
                    initialBottom
                )
                insets
            }
            ViewCompat.requestApplyInsets(view)
        }

        /** Applies the system bar insets as padding on the left, right and bottom of [view]. */
        fun applyBottomSystemBarInsetsToPadding(view: View) {
            val initialLeft = view.paddingLeft
            val initialTop = view.paddingTop
            val initialRight = view.paddingRight
            val initialBottom = view.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(view) { target, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
                )
                target.setPadding(
                    initialLeft + bars.left, initialTop, initialRight + bars.right,
                    initialBottom + bars.bottom
                )
                insets
            }
            ViewCompat.requestApplyInsets(view)
        }
    }
}
