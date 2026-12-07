/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** The page load logic of the image viewer, without views. */
class PageLoadControllerTest {
    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError("$name touched: ${method.name}")
            }
        } as Path

    private val page = path("1.jpg")
    private var selected: Path? = page
    private val loads = PageLoadController { it == selected }

    private fun startedLoad(progressBytes: Long = 0): PageLoadState =
        PageLoadState().also {
            loads.onLoadBegin(page, it)
            it.markStarted(progressBytes)
        }

    @Test
    fun aNewLoadStartsLoadingAndClearsAnEarlierFailure() {
        val state = PageLoadState()
        loads.onFailed(page, state)
        assertTrue(loads.hasFailed(page))

        loads.onLoadBegin(page, state)

        assertEquals(LoadPhase.LOADING, state.phase)
        assertFalse(state.loadStarted)
        assertFalse(loads.hasFailed(page))
    }

    @Test
    fun aLoadThatReadMoreSinceTheLastCheckIsCheckedAgain() {
        val state = startedLoad(progressBytes = 10)

        assertEquals(StallCheck.CHECK_AGAIN, loads.onStallCheck(page, state, progressBytes = 20))
        assertEquals(20, state.checkedProgressBytes)
        assertEquals(StallCheck.TIME_OUT, loads.onStallCheck(page, state, progressBytes = 20))
    }

    @Test
    fun aStalledNeighborIsOnlyRememberedAndTimesOutWhenSelected() {
        selected = null
        val state = startedLoad()

        assertEquals(StallCheck.NONE, loads.onStallCheck(page, state, progressBytes = 0))
        assertTrue(state.timeoutPending)

        selected = page
        assertEquals(StallCheck.TIME_OUT, loads.onSelected(state, 0, hasScheduledCheck = false))
    }

    @Test
    fun aStalledNeighborThatReadMoreMeanwhileIsCheckedAgainWhenSelected() {
        selected = null
        val state = startedLoad()
        loads.onStallCheck(page, state, progressBytes = 0)

        selected = page
        assertEquals(StallCheck.CHECK_AGAIN, loads.onSelected(state, 5, hasScheduledCheck = false))
        assertFalse(state.timeoutPending)
    }

    @Test
    fun aSelectedLoadIsCheckedOnlyOnceItStartedAndHasNoCheckScheduled() {
        val state = PageLoadState().also { loads.onLoadBegin(page, it) }
        assertEquals(StallCheck.NONE, loads.onSelected(state, 0, hasScheduledCheck = false))

        state.markStarted(0)
        assertEquals(StallCheck.NONE, loads.onSelected(state, 0, hasScheduledCheck = true))
        assertEquals(StallCheck.CHECK_AGAIN, loads.onSelected(state, 0, hasScheduledCheck = false))
    }

    @Test
    fun aPageThatShowsAPreviewOrItsImageIsNotTimedOut() {
        val state = startedLoad()
        loads.onPreview(state)
        assertEquals(StallCheck.NONE, loads.onStallCheck(page, state, 0))
        assertEquals(StallCheck.NONE, loads.onSelected(state, 0, hasScheduledCheck = false))

        loads.onLoaded(page, state)
        assertEquals(LoadPhase.LOADED, state.phase)
        assertEquals(StallCheck.NONE, loads.onStallCheck(page, state, 0))
    }

    @Test
    fun aNewLoadForgetsAStallOfThePreviousLoad() {
        selected = null
        val state = startedLoad()
        loads.onStallCheck(page, state, progressBytes = 0)
        assertTrue(state.timeoutPending)

        loads.onLoadBegin(path("2.jpg"), state)

        assertFalse(state.timeoutPending)
    }

    @Test
    fun aTimedOutPageKeepsLoadingAndIsNotReloadedWhileItsLoadRuns() {
        val state = startedLoad()

        loads.onTimedOut(page, state)

        assertEquals(LoadPhase.LOADING, state.phase)
        assertTrue(loads.hasFailed(page))
        assertFalse(loads.takeFailedForReload(page) { true })
        assertTrue(loads.hasFailed(page))
        assertTrue(loads.takeFailedForReload(page) { false })
        assertFalse(loads.hasFailed(page))
    }

    @Test
    fun aFailedPageIsReloadedOnceWithoutAskingWhetherItsLoadRuns() {
        val state = startedLoad()
        loads.onFailed(page, state)

        assertTrue(loads.takeFailedForReload(page) { throw AssertionError("not a timeout") })
        assertFalse(loads.takeFailedForReload(page) { false })
    }

    @Test
    fun aLateImageClearsTheTimeoutErrorPage() {
        val state = startedLoad()
        loads.onTimedOut(page, state)

        loads.onLoaded(page, state)

        assertFalse(loads.hasFailed(page))
        assertFalse(loads.takeFailedForReload(page) { false })
    }
}
