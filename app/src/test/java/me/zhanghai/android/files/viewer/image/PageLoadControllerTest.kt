/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import kotlinx.coroutines.runBlocking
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
    private val windowPaths = mutableSetOf(page)
    private val loads = PageLoadController(
        isInWindow = { it in windowPaths }, isSelected = { it == selected }
    )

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

    /** A holder with the state the window logic reads. */
    private class FakeSlot(
        override val boundPath: Path?,
        phase: LoadPhase = LoadPhase.LOADING,
        override val read: ViewerSwipeWindow.Read? = boundPath?.let { ViewerSwipeWindow.Read(it) },
        override var cancelledOutsideWindow: Boolean = false,
        override val isAttached: Boolean = true,
        override val hasReadWholeFile: Boolean = false
    ) : LoadSlot {
        override val load = PageLoadState().also { it.phase = phase }
    }

    private fun slot(
        path: Path = page,
        phase: LoadPhase = LoadPhase.LOADING,
        cancelledRead: Boolean = false,
        cancelledOutsideWindow: Boolean = false,
        attached: Boolean = true
    ) = FakeSlot(path, phase, ViewerSwipeWindow.Read(path).also { if (cancelledRead) it.cancel() },
        cancelledOutsideWindow, attached)

    @Test
    fun aSlotWithoutAReadDoesNotKeepItsLoad() {
        assertFalse(loads.keepsItsLoad(FakeSlot(page, read = null), page))
    }

    @Test
    fun aShownPageKeepsItsLoadAndAFailedOneDoesNot() {
        assertTrue(loads.keepsItsLoad(slot(phase = LoadPhase.LOADED, cancelledRead = true), page))
        assertFalse(loads.keepsItsLoad(slot(phase = LoadPhase.FAILED), page))
    }

    @Test
    fun aRunningLoadIsKept() {
        assertTrue(loads.keepsItsLoad(slot(), page))
        assertTrue(loads.keepsItsLoad(slot(phase = LoadPhase.PREVIEW), page))
    }

    @Test
    fun aLoadCancelledByTheWindowWaitsUntilItsPageIsBackInTheWindow() {
        val cancelled = slot(cancelledRead = true, cancelledOutsideWindow = true)
        windowPaths.clear()
        assertTrue("still outside: waits", loads.keepsItsLoad(cancelled, page))
        windowPaths.add(page)
        assertFalse("back in the window: loads again", loads.keepsItsLoad(cancelled, page))
    }

    @Test
    fun aFlagWithoutACancelledReadInTheWindowDoesNotKeepTheLoad() {
        assertFalse(loads.keepsItsLoad(slot(cancelledOutsideWindow = true), page))
    }

    @Test
    fun anotherHolderThatLoadsOrShowsThePageIsARunningLoad() {
        val me = slot()
        assertTrue(loads.hasRunningLoad(page, me, listOf(me, slot())))
        assertTrue(loads.hasRunningLoad(page, me, listOf(me, slot(phase = LoadPhase.LOADED, cancelledRead = true))))
    }

    @Test
    fun theHolderItselfAndStoppedOrOtherPagesAreNoRunningLoad() {
        val me = slot()
        val other = path("2.jpg")
        assertFalse(loads.hasRunningLoad(page, me, listOf(me)))
        assertFalse(loads.hasRunningLoad(page, me, listOf(me, slot(cancelledRead = true))))
        assertFalse(loads.hasRunningLoad(page, me, listOf(me, slot(cancelledOutsideWindow = true))))
        assertFalse(loads.hasRunningLoad(page, me, listOf(me, slot(path = other))))
    }

    @Test
    fun anAttachedHolderLoadsAgainWhenItsReadWasCancelledAndNobodyElseLoadsThePage() {
        val me = slot(cancelledRead = true)
        assertTrue(loads.needsLoadOnAttach(me, listOf(me)))
        assertFalse("another holder loads it", loads.needsLoadOnAttach(me, listOf(me, slot())))
        assertFalse("shown", loads.needsLoadOnAttach(slot(phase = LoadPhase.LOADED, cancelledRead = true), emptyList()))
        assertFalse("read still runs", loads.needsLoadOnAttach(slot(), emptyList()))
        windowPaths.clear()
        assertFalse("outside the window", loads.needsLoadOnAttach(me, listOf(me)))
        assertFalse("no page", loads.needsLoadOnAttach(FakeSlot(null, read = null), emptyList()))
    }

    @Test
    fun leavingTheWindowCancelsTheReadAndMarksTheSlotOnce() {
        val me = slot()
        assertTrue(loads.cancelOutsideWindow(me))
        assertTrue(me.cancelledOutsideWindow)
        assertTrue(me.read!!.isCancelled)
        assertFalse("already cancelled", loads.cancelOutsideWindow(me))
    }

    @Test
    fun aShownPageStaysWhenItLeavesTheWindow() {
        val shown = slot(phase = LoadPhase.LOADED)
        assertFalse(loads.cancelOutsideWindow(shown))
        assertFalse(shown.cancelledOutsideWindow)
        assertFalse(shown.read!!.isCancelled)
    }

    @Test
    fun theWindowUpdateCancelsPagesOutsideAndRestartsPagesBackInside() {
        val inside = path("2.jpg")
        val outside = path("3.jpg")
        windowPaths.add(inside)
        val leaving = slot(path = outside)
        val back = slot(path = inside, cancelledRead = true, cancelledOutsideWindow = true)
        val running = slot(path = page)
        val cancelled = mutableListOf<LoadSlot>()

        val restarts = loads.updateForWindow(listOf(leaving, back, running), cancelled::add)

        assertEquals(listOf<LoadSlot>(leaving), cancelled)
        assertTrue(leaving.read!!.isCancelled)
        assertEquals(listOf(back), restarts)
        assertFalse("the new load starts without the flag", back.cancelledOutsideWindow)
        assertFalse(running.read!!.isCancelled)
    }

    @Test
    fun theWindowUpdateStartsOneLoadPerPageAndPrefersTheAttachedHolder() {
        val dropped = slot(cancelledRead = true, attached = false)
        val attached = slot(cancelledRead = true, attached = true)
        val alsoAttached = slot(cancelledRead = true, attached = true)

        val restarts = loads.updateForWindow(listOf(dropped, attached, alsoAttached)) {}

        assertEquals(listOf(attached), restarts)
    }

    @Test
    fun theWindowUpdateLeavesShownAndRunningPagesAlone() {
        val shown = slot(phase = LoadPhase.LOADED, cancelledRead = true)
        val running = slot()

        val restarts = loads.updateForWindow(listOf(shown, running)) {
            throw AssertionError("nothing leaves the window")
        }

        assertTrue(restarts.isEmpty())
        assertFalse(shown.cancelledOutsideWindow)
    }

    private val remotePaths = mutableSetOf<Path>()

    private val yieldingLoads = PageLoadController(
        isInWindow = { it in windowPaths }, isSelected = { it == selected },
        isRemote = { it in remotePaths }
    )

    private fun started(slot: FakeSlot): FakeSlot = slot.also { it.load.markStarted(0) }

    @Test
    fun aStartedRemoteNeighborYieldsWhileTheSelectedPageIsNotShown() {
        val neighbor = path("2.jpg")
        windowPaths.add(neighbor)
        remotePaths += listOf(page, neighbor)
        val reading = started(slot(path = neighbor))
        val previewing = started(slot(path = neighbor, phase = LoadPhase.PREVIEW))
        val selectedLoading = started(slot(path = page))

        assertEquals(
            listOf(reading, previewing),
            yieldingLoads.loadsToYield(listOf(reading, previewing, selectedLoading), page)
        )
        // No holder shows the selected page yet: it has not loaded either.
        assertEquals(listOf(reading), yieldingLoads.loadsToYield(listOf(reading), page))
    }

    @Test
    fun noNeighborYieldsOnceTheSelectedPageIsShownOrFailed() {
        val neighbor = path("2.jpg")
        windowPaths.add(neighbor)
        remotePaths += listOf(page, neighbor)
        for (phase in listOf(LoadPhase.LOADED, LoadPhase.FAILED)) {
            val reading = started(slot(path = neighbor))
            val selected = slot(path = page, phase = phase)
            assertTrue(
                phase.name, yieldingLoads.loadsToYield(listOf(reading, selected), page).isEmpty()
            )
        }
    }

    @Test
    fun onlyRunningRemoteNeighborsYield() {
        val neighbor = path("2.jpg")
        val local = path("3.jpg")
        val outside = path("4.jpg")
        windowPaths += listOf(neighbor, local)
        remotePaths += listOf(page, neighbor, outside)
        val waitingAtTheGate = slot(path = neighbor)
        val shown = started(slot(path = neighbor, phase = LoadPhase.LOADED))
        val failed = started(slot(path = neighbor, phase = LoadPhase.FAILED))
        val cancelled = started(slot(path = neighbor, cancelledRead = true))
        val cancelledByTheWindow = started(slot(path = neighbor, cancelledOutsideWindow = true))
        val localFile = started(slot(path = local))
        val outsideTheWindow = started(slot(path = outside))

        val yielding = yieldingLoads.loadsToYield(
            listOf(
                waitingAtTheGate, shown, failed, cancelled, cancelledByTheWindow, localFile,
                outsideTheWindow
            ),
            page
        )

        assertTrue(yielding.isEmpty())
    }

    /**
     * A neighbor that has read its file and only decodes it now holds no read turn, so the
     * selected page never waits for it. Stopping it would throw a whole read away: in a device
     * log a 29 MB file was read completely, yielded while it decoded, and read again.
     */
    @Test
    fun aNeighborThatNeitherHoldsNorWaitsForAReadTurnDoesNotYield() {
        val neighbor = path("2.jpg")
        windowPaths.add(neighbor)
        remotePaths += listOf(page, neighbor)
        val readPriority = ViewerReadPriority()
        val turnAwareLoads = PageLoadController(
            isInWindow = { it in windowPaths }, isSelected = { it == selected },
            isRemote = { it in remotePaths }, usesReadTurn = readPriority::isHoldingOrWaiting
        )
        val decoding = started(slot(path = neighbor))

        assertTrue(turnAwareLoads.loadsToYield(listOf(decoding), page).isEmpty())

        // While it reads, it holds the turn and yields as before.
        val turn = runBlocking { readPriority.acquire(neighbor) }
        assertEquals(listOf(decoding), turnAwareLoads.loadsToYield(listOf(decoding), page))
        readPriority.release(turn)
        assertTrue(turnAwareLoads.loadsToYield(listOf(decoding), page).isEmpty())
    }

    @Test
    fun aNeighborThatHasReadItsWholeFileDoesNotYield() {
        val neighbor = path("2.jpg")
        windowPaths.add(neighbor)
        remotePaths += listOf(page, neighbor)
        val readAll = started(
            FakeSlot(neighbor, read = ViewerSwipeWindow.Read(neighbor), hasReadWholeFile = true)
        )
        val stillReading = started(slot(path = neighbor))

        assertEquals(
            listOf(stillReading), yieldingLoads.loadsToYield(listOf(readAll, stillReading), page)
        )
    }
}
