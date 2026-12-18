/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.app.Activity
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The image viewer's immersive mode and app bar insets, now without SystemUiHelper and insetter. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImmersiveSystemUiTest {
    private lateinit var activity: Activity
    private val changes = mutableListOf<Boolean>()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_MaterialFiles_Immersive)
    }

    private fun controller() =
        WindowCompat.getInsetsController(activity.window, activity.window.decorView)

    private fun barInsets(left: Int, top: Int, right: Int, bottom: Int): WindowInsetsCompat =
        WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(left, top, right, bottom))
            .build()

    @Test
    fun startsShownAndUsesTransientBarsBySwipe() {
        val systemUi = ImmersiveSystemUi(activity) { changes += it }
        assertTrue(systemUi.isShowing)
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            controller().systemBarsBehavior
        )
        assertTrue(changes.isEmpty())
    }

    @Test
    fun toggleHidesAndShowsTheBarsAndReportsEachChangeOnce() {
        val systemUi = ImmersiveSystemUi(activity) { changes += it }
        systemUi.show()
        assertTrue(changes.isEmpty())

        systemUi.toggle()
        assertFalse(systemUi.isShowing)
        systemUi.hide()
        assertEquals(listOf(false), changes)

        systemUi.toggle()
        assertTrue(systemUi.isShowing)
        assertEquals(listOf(false, true), changes)
    }

    @Test
    fun appBarPaddingAddsTheSystemBarInsetsOnLeftTopAndRight() {
        val appBar = FrameLayout(activity).apply { setPadding(1, 2, 3, 4) }
        activity.setContentView(appBar)
        ImmersiveSystemUi.applySystemBarInsetsToPadding(appBar)
        val insets = barInsets(10, 20, 30, 40)
        ViewCompat.dispatchApplyWindowInsets(appBar, insets)
        assertEquals(
            listOf(11, 22, 33, 4),
            listOf(appBar.paddingLeft, appBar.paddingTop, appBar.paddingRight, appBar.paddingBottom)
        )

        // Applying again does not add the insets twice, as insetter kept the initial padding.
        ViewCompat.dispatchApplyWindowInsets(appBar, insets)
        assertEquals(22, appBar.paddingTop)
    }

    @Test
    fun appBarPaddingFollowsAChangedInset() {
        val appBar: View = FrameLayout(activity)
        activity.setContentView(appBar)
        ImmersiveSystemUi.applySystemBarInsetsToPadding(appBar)
        ViewCompat.dispatchApplyWindowInsets(appBar, barInsets(0, 24, 0, 0))
        assertEquals(24, appBar.paddingTop)
        ViewCompat.dispatchApplyWindowInsets(appBar, barInsets(0, 0, 0, 0))
        assertEquals(0, appBar.paddingTop)
    }

    @Test
    fun controlsPaddingAddsTheSystemBarInsetsOnLeftRightAndBottom() {
        val controls = FrameLayout(activity).apply { setPadding(1, 2, 3, 4) }
        activity.setContentView(controls)
        ImmersiveSystemUi.applyBottomSystemBarInsetsToPadding(controls)
        val insets = barInsets(10, 20, 30, 40)
        ViewCompat.dispatchApplyWindowInsets(controls, insets)
        assertEquals(
            listOf(11, 2, 33, 44),
            listOf(
                controls.paddingLeft, controls.paddingTop, controls.paddingRight,
                controls.paddingBottom
            )
        )

        // Applying again does not add the insets twice, as insetter kept the initial padding.
        ViewCompat.dispatchApplyWindowInsets(controls, insets)
        assertEquals(44, controls.paddingBottom)
    }

    @Test
    fun controlsPaddingFollowsAChangedInset() {
        val controls: View = FrameLayout(activity)
        activity.setContentView(controls)
        ImmersiveSystemUi.applyBottomSystemBarInsetsToPadding(controls)
        ViewCompat.dispatchApplyWindowInsets(controls, barInsets(0, 0, 0, 48))
        assertEquals(48, controls.paddingBottom)
        ViewCompat.dispatchApplyWindowInsets(controls, barInsets(0, 0, 0, 0))
        assertEquals(0, controls.paddingBottom)
    }
}
