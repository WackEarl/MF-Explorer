/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import me.zhanghai.android.files.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Architecture review B-2: the *Unsafe animation functions ran in GlobalScope, so they were not
 * bound to the view. Now they run in a scope of the view that is cancelled when the view is
 * detached.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewAnimationScopeTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    private val parent = FrameLayout(activity)

    private fun attachedView(): TextView {
        val view = TextView(activity)
        parent.addView(view)
        activity.setContentView(parent)
        return view
    }

    @Test
    fun aFadeIsCancelledWhenTheViewIsDetached() {
        val view = attachedView()
        view.fadeOutUnsafe()
        val job = view.getTag(R.id.fade_job) as Job
        assertTrue(job.isActive)

        parent.removeView(view)

        assertFalse("the fade kept running after the view was detached", job.isActive)
    }

    @Test
    fun aSlideIsCancelledWhenTheViewIsDetached() {
        val view = attachedView()
        view.slideOutUnsafe(Gravity.BOTTOM)
        val scope = view.getTag(R.id.view_animation_scope) as CoroutineScope
        val job = scope.coroutineContext[Job]!!
        assertTrue(job.isActive)

        parent.removeView(view)

        assertFalse("the slide kept running after the view was detached", job.isActive)
    }

    @Test
    fun aViewAnimatesAgainAfterItIsAttachedAgain() {
        val view = attachedView()
        view.fadeInUnsafe(true)
        parent.removeView(view)
        parent.addView(view)

        view.fadeOutUnsafe()
        val job = view.getTag(R.id.fade_job) as Job

        assertTrue("a re-attached view could not start a new fade", job.isActive)
    }
}
