/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.view.View.OnAttachStateChangeListener
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import androidx.core.view.children
import androidx.core.view.isGone
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.inputMethodManager

fun View.doOnGlobalLayout(block: () -> Unit): OneShotGlobalLayoutListener =
    OneShotGlobalLayoutListener.add(this, block)

/** @see androidx.core.view.OneShotPreDrawListener */
class OneShotGlobalLayoutListener private constructor(
    private val view: View,
    private val block: () -> Unit
) : ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private var viewTreeObserver = view.viewTreeObserver

    override fun onPreDraw(): Boolean {
        removeListener()
        block()
        return true
    }

    override fun onViewAttachedToWindow(view: View) {
        viewTreeObserver = view.viewTreeObserver
    }

    override fun onViewDetachedFromWindow(view: View) {
        removeListener()
    }

    fun removeListener() {
        if (viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnPreDrawListener(this)
        } else {
            view.viewTreeObserver.removeOnPreDrawListener(this)
        }
        view.removeOnAttachStateChangeListener(this)
    }

    companion object {
        fun add(view: View, block: () -> Unit): OneShotGlobalLayoutListener =
            OneShotGlobalLayoutListener(view, block).also {
                view.viewTreeObserver.addOnPreDrawListener(it)
                view.addOnAttachStateChangeListener(it)
            }
    }
}

inline fun <reified T : View> View.findViewByClass(): T? = findViewByClass(T::class.java)

fun <T : View> View.findViewByClass(clazz: Class<T>): T? {
    if (clazz.isInstance(this)) {
        @Suppress("UNCHECKED_CAST")
        return this as T
    }
    if (this is ViewGroup) {
        children.forEach {
            it.findViewByClass(clazz)?.let { return it }
        }
    }
    return null
}

val View.isLayoutDirectionRtl: Boolean
    get() = layoutDirection == View.LAYOUT_DIRECTION_RTL

var View.layoutInStatusBar: Boolean
    get() = systemUiVisibility.hasBits(View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    set(value) {
        systemUiVisibility = if (value) {
            systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else {
            systemUiVisibility andInv View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        }
    }

var View.layoutInNavigation: Boolean
    get() = systemUiVisibility.hasBits(View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    set(value) {
        systemUiVisibility = if (value) {
            systemUiVisibility or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else {
            systemUiVisibility andInv View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

suspend fun View.fadeIn(force: Boolean = false) {
    nextFadeGeneration()
    if (!isVisible) {
        alpha = 0f
        isVisible = true
    }
    animate().run {
        alpha(1f)
        if (!(isLaidOut || force) || (isVisible && alpha == 1f)) {
            duration = 0
        } else {
            duration = context.shortAnimTime.toLong()
            interpolator = context.getInterpolator(android.R.interpolator.fast_out_slow_in)
        }
        start()
        awaitEnd()
    }
}

fun View.fadeInUnsafe(force: Boolean = false) {
    launchFade { fadeIn(force) }
}

suspend fun View.fadeOut(force: Boolean = false, gone: Boolean = false) {
    val generation = nextFadeGeneration()
    animate().run {
        alpha(0f)
        if (!(isLaidOut || force) || (!isVisible || alpha == 0f)) {
            duration = 0
        } else {
            duration = context.shortAnimTime.toLong()
            interpolator = context.getInterpolator(android.R.interpolator.fast_out_linear_in)
        }
        start()
        awaitEnd()
    }
    // A newer fadeIn (e.g. showError()) may already have shown this view, or a
    // duration-0 end may have been posted before that fadeIn replaced the
    // animator listener. Do not hide in either case.
    if (generation != fadeGeneration()) {
        return
    }
    if (gone) {
        isGone = true
    } else {
        isInvisible = true
    }
}

fun View.fadeOutUnsafe(force: Boolean = false, gone: Boolean = false) {
    launchFade { fadeOut(force, gone) }
}

suspend fun View.fadeToVisibility(visible: Boolean, force: Boolean = false, gone: Boolean = false) {
    if (visible) {
        fadeIn(force)
    } else {
        fadeOut(force, gone)
    }
}

fun View.fadeToVisibilityUnsafe(visible: Boolean, force: Boolean = false, gone: Boolean = false) {
    launchFade { fadeToVisibility(visible, force, gone) }
}

private fun View.fadeGeneration(): Int =
    getTag(R.id.fade_generation) as? Int ?: 0

private fun View.nextFadeGeneration(): Int {
    val generation = fadeGeneration() + 1
    setTag(R.id.fade_generation, generation)
    return generation
}

/**
 * One fade at a time: a later fadeIn must cancel an in-flight fadeOut so the
 * earlier job cannot hide the view after [awaitEnd].
 */
private fun View.launchFade(block: suspend () -> Unit) {
    (getTag(R.id.fade_job) as? Job)?.cancel()
    animate().cancel()
    setTag(
        R.id.fade_job,
        animationScope().launch { block() }
    )
}

@SuppressLint("RtlHardcoded")
suspend fun View.slideIn(gravity: Int, force: Boolean = false) {
    isVisible = true
    animate().run {
        when (Gravity.getAbsoluteGravity(gravity, layoutDirection)) {
            Gravity.LEFT, Gravity.RIGHT -> translationX(0f)
            Gravity.TOP, Gravity.BOTTOM -> translationY(0f)
        }
        if (!(isLaidOut || force)) {
            duration = 0
        } else {
            duration = context.shortAnimTime.toLong()
            interpolator = context.getInterpolator(android.R.interpolator.fast_out_slow_in)
        }
        start()
        awaitEnd()
    }
}

suspend fun View.slideInUnsafe(gravity: Int, force: Boolean = false) {
    animationScope().launch { slideIn(gravity, force) }
}

@SuppressLint("RtlHardcoded")
suspend fun View.slideOut(gravity: Int, force: Boolean = false, gone: Boolean = false) {
    animate().run {
        when (Gravity.getAbsoluteGravity(gravity, layoutDirection)) {
            Gravity.LEFT -> translationX((-right).toFloat())
            Gravity.RIGHT -> translationX(((parent as View).width - left).toFloat())
            Gravity.TOP -> translationY((-bottom).toFloat())
            Gravity.BOTTOM -> translationY(((parent as View).height - top).toFloat())
        }
        if (!(isLaidOut || force)) {
            duration = 0
        } else {
            duration = context.shortAnimTime.toLong()
            interpolator = context.getInterpolator(android.R.interpolator.fast_out_linear_in)
        }
        start()
        awaitEnd()
    }
    if (gone) {
        isGone = true
    } else {
        isInvisible = true
    }
}

fun View.slideOutUnsafe(gravity: Int, force: Boolean = false, gone: Boolean = false) {
    animationScope().launch { slideOut(gravity, force, gone) }
}

suspend fun View.slideToVisibility(
    gravity: Int,
    visible: Boolean,
    force: Boolean = false,
    gone: Boolean = false
) {
    if (visible) {
        slideIn(gravity, force)
    } else {
        slideOut(gravity, force, gone)
    }
}

fun View.slideToVisibilityUnsafe(
    gravity: Int,
    visible: Boolean,
    force: Boolean = false,
    gone: Boolean = false
) {
    animationScope().launch {
        slideToVisibility(gravity, visible, force, gone)
    }
}

/**
 * A scope on the main thread that belongs to this view and is cancelled when the view is
 * detached from the window, so an animation started with one of the *Unsafe functions does not
 * outlive its view. A view that is attached again gets a new scope.
 */
private fun View.animationScope(): CoroutineScope {
    (getTag(R.id.view_animation_scope) as? CoroutineScope)?.let { return it }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    setTag(R.id.view_animation_scope, scope)
    addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {}

        override fun onViewDetachedFromWindow(view: View) {
            scope.cancel()
            if (view.getTag(R.id.view_animation_scope) === scope) {
                view.setTag(R.id.view_animation_scope, null)
            }
            view.removeOnAttachStateChangeListener(this)
        }
    })
    return scope
}

fun View.showSoftInput() {
    inputMethodManager.showSoftInput(this, 0)
}

fun View.hideSoftInput() {
    inputMethodManager.hideSoftInputFromWindow(windowToken, InputMethodManager.HIDE_NOT_ALWAYS)
}
