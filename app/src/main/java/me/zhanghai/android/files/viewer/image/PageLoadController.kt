/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path

/** How far the load of a page is. Only [LOADING] can turn into the timeout error page. */
internal enum class LoadPhase { LOADING, PREVIEW, LOADED, FAILED }

/**
 * The load state of the page that a viewer holder shows, without its views. Every new load of
 * the holder starts from a fresh state (see [PageLoadController.onLoadBegin]).
 */
internal class PageLoadState {
    var phase = LoadPhase.LOADING
        internal set

    /** The neighbor preload gate let this load start. */
    var loadStarted = false
        private set

    /** Bytes read at the last stall check. */
    var checkedProgressBytes = 0L
        private set

    /** Stalled while it was a neighbor. Checked again when the page is selected. */
    var timeoutPending = false
        private set

    internal fun begin() {
        phase = LoadPhase.LOADING
        loadStarted = false
        checkedProgressBytes = 0
        // A stall of the previous load must not time out this one when its page is selected.
        timeoutPending = false
    }

    internal fun markStarted(progressBytes: Long) {
        loadStarted = true
        checkedProgressBytes = progressBytes
    }

    /** Remembers [progressBytes] if the load read more since the last check. */
    internal fun madeProgress(progressBytes: Long): Boolean {
        if (progressBytes <= checkedProgressBytes) {
            return false
        }
        checkedProgressBytes = progressBytes
        return true
    }

    internal fun markTimeoutPending(pending: Boolean) {
        timeoutPending = pending
    }
}

/** What the adapter does after a stall check of a loading page. */
internal enum class StallCheck {
    /** Nothing: the page is not loading, or its next check is already scheduled. */
    NONE,

    /** The load is making progress or was not checked yet. Check it again after the timeout. */
    CHECK_AGAIN,

    /** The load has stalled. Show the timeout error page; the load goes on. */
    TIME_OUT
}

/**
 * A holder of the viewer as the load logic sees it, without its views. The load logic reads and
 * changes the load state of the page it shows, and asks whether the holder is attached.
 */
internal interface LoadSlot {
    val load: PageLoadState

    /** The path this holder shows. */
    val boundPath: Path?

    /** The window read of the current bind. Cancelled when the page leaves the window. */
    val read: ViewerSwipeWindow.Read?

    /** The read was not started or was cancelled because the page is outside the window. */
    var cancelledOutsideWindow: Boolean

    val isAttached: Boolean

    /**
     * The load has read all bytes of its file, e.g. a large image that only decodes now.
     * Stopping it would throw that read away and read the whole file again.
     */
    val hasReadWholeFile: Boolean
        get() = false
}

/**
 * The load logic of the image viewer pages that needs no views: which pages failed or timed out,
 * whether a failed page is loaded again, when a stalled load shows the error page, and which
 * loads the swipe window ([isInWindow]) cancels or starts again. The adapter applies the results
 * to the views of its holders. Used on the main thread only.
 */
internal class PageLoadController(
    private val isInWindow: (Path) -> Boolean,
    private val isSelected: (Path) -> Boolean,
    private val isRemote: (Path) -> Boolean = { it.isRemotePathSafe },
    private val usesReadTurn: (Path) -> Boolean = { true }
) {
    /** Pages whose last load failed, e.g. a neighbor preloaded while the share was offline. */
    private val failedPaths = mutableSetOf<Path>()

    /** Pages whose error page comes from the UI timeout while their load may still run. */
    private val timedOutPaths = mutableSetOf<Path>()

    fun hasFailed(path: Path): Boolean = path in failedPaths

    /** A new load of [path] begins in [state]. */
    fun onLoadBegin(path: Path, state: PageLoadState) {
        failedPaths.remove(path)
        timedOutPaths.remove(path)
        state.begin()
    }

    /** Something of the image is visible, e.g. the cached thumbnail. A stall must not cover it. */
    fun onPreview(state: PageLoadState) {
        state.phase = LoadPhase.PREVIEW
    }

    /** The page shows its image, also one that arrived after the timeout error page. */
    fun onLoaded(path: Path, state: PageLoadState) {
        failedPaths.remove(path)
        timedOutPaths.remove(path)
        state.phase = LoadPhase.LOADED
    }

    /** The load of [path] ended with an error. */
    fun onFailed(path: Path, state: PageLoadState) {
        failedPaths.add(path)
        state.phase = LoadPhase.FAILED
    }

    /** The stalled load of [path] shows the timeout error page. The error page is a UI state. */
    fun onTimedOut(path: Path, state: PageLoadState) {
        state.markTimeoutPending(false)
        failedPaths.add(path)
        timedOutPaths.add(path)
        // The load goes on, and an image that arrives later replaces the error page.
        state.phase = LoadPhase.LOADING
    }

    /**
     * Whether the failed page [path] is loaded again, e.g. when it is selected or its error page
     * is tapped. A page that only timed out while its load still runs ([isLoadActive]) is not:
     * a late image replaces its error page, so it is not thrown away and started again.
     */
    fun takeFailedForReload(path: Path, isLoadActive: () -> Boolean): Boolean {
        if (path in timedOutPaths && isLoadActive()) {
            return false
        }
        if (!failedPaths.remove(path)) {
            return false
        }
        timedOutPaths.remove(path)
        return true
    }

    /**
     * The load timeout of [path] ran out. A load that read more bytes since the last check is
     * not stalled. A stalled load of the selected page times out; a stalled neighbor is only
     * remembered and checked again when it is selected (see [onSelected]).
     */
    fun onStallCheck(path: Path, state: PageLoadState, progressBytes: Long): StallCheck {
        if (state.phase != LoadPhase.LOADING) {
            return StallCheck.NONE
        }
        if (state.madeProgress(progressBytes)) {
            return StallCheck.CHECK_AGAIN
        }
        if (!isSelected(path)) {
            state.markTimeoutPending(true)
            return StallCheck.NONE
        }
        return StallCheck.TIME_OUT
    }

    /**
     * The page of [state] is selected. A neighbor that started loading earlier and stalled since
     * times out now, and one that is still loading is checked from now on.
     */
    fun onSelected(state: PageLoadState, progressBytes: Long, hasScheduledCheck: Boolean): StallCheck {
        if (state.phase != LoadPhase.LOADING || !state.loadStarted) {
            return StallCheck.NONE
        }
        if (state.timeoutPending) {
            if (state.madeProgress(progressBytes)) {
                state.markTimeoutPending(false)
                return StallCheck.CHECK_AGAIN
            }
            return StallCheck.TIME_OUT
        }
        return if (hasScheduledCheck) StallCheck.NONE else StallCheck.CHECK_AGAIN
    }

    /** The [slot] shows [path] and its load is running, shown, or waiting to enter the window. */
    fun keepsItsLoad(slot: LoadSlot, path: Path): Boolean {
        val read = slot.read ?: return false
        if (slot.load.phase == LoadPhase.LOADED) {
            return true
        }
        if (slot.load.phase == LoadPhase.FAILED) {
            return false
        }
        if (!read.isCancelled && !slot.cancelledOutsideWindow) {
            return true
        }
        // Cancelled because the page was outside the window. It is loaded again when the page
        // enters the window (see updateForWindow()).
        return !isInWindow(path)
    }

    /** Another of the [slots] shows [path] and is loading it or has loaded it. */
    fun hasRunningLoad(path: Path, except: LoadSlot, slots: Collection<LoadSlot>): Boolean =
        slots.any { other ->
            other !== except && other.boundPath == path &&
                (other.load.phase == LoadPhase.LOADED ||
                    (other.read?.isCancelled == false && !other.cancelledOutsideWindow))
        }

    /**
     * The [slot] is attached to the window again. Its page loads again if the read was cancelled
     * while the page was outside the window and no other holder loads or shows the page.
     */
    fun needsLoadOnAttach(slot: LoadSlot, slots: Collection<LoadSlot>): Boolean {
        val path = slot.boundPath ?: return false
        return slot.read?.isCancelled == true && isInWindow(path) &&
            slot.load.phase != LoadPhase.LOADED && !hasRunningLoad(path, slot, slots)
    }

    /**
     * The page of [slot] left the swipe window: its read is cancelled and it is marked as
     * cancelled by the window, so it is loaded again when the page is back. Returns whether the
     * caller has to stop the load itself; a page that is shown or was cancelled already is not.
     */
    fun cancelOutsideWindow(slot: LoadSlot): Boolean {
        if (slot.load.phase == LoadPhase.LOADED || slot.cancelledOutsideWindow) {
            return false
        }
        slot.cancelledOutsideWindow = true
        slot.read?.cancel()
        return true
    }

    /**
     * The slots of [slots] that stop their load so the selected page [selectedPath] reads first,
     * and start it again (see [ImagePageLoader.loadImage]), where they wait for the selected page
     * at the neighbor preload gate.
     *
     * All viewer reads of a remote share take one turn at a time (see [ViewerReadPriority]), and
     * a read that has its turn keeps it until it is done. A page the user has swiped away from,
     * but that is still in the window, may be in the middle of reading a large file, and the page
     * the user looks at now would wait for all of it. Only loads of remote files that have
     * started and are still running stop, and only while the selected page is not shown yet.
     *
     * A load that neither holds nor waits for a read turn ([usesReadTurn]) keeps no read waiting,
     * e.g. one that has read its file and decodes it now. It goes on, and so does a load that has
     * read all of its file: stopping either would only throw away bytes read already.
     */
    fun <S : LoadSlot> loadsToYield(slots: Collection<S>, selectedPath: Path): List<S> {
        val selectedDone = slots.any {
            it.boundPath == selectedPath &&
                (it.load.phase == LoadPhase.LOADED || it.load.phase == LoadPhase.FAILED)
        }
        if (selectedDone) {
            return emptyList()
        }
        return slots.filter { slot ->
            val path = slot.boundPath
            path != null && path != selectedPath && isRemote(path) && isInWindow(path) &&
                slot.load.loadStarted &&
                (slot.load.phase == LoadPhase.LOADING || slot.load.phase == LoadPhase.PREVIEW) &&
                slot.read?.isCancelled == false && !slot.cancelledOutsideWindow &&
                !slot.hasReadWholeFile && usesReadTurn(path)
        }
    }

    /**
     * The swipe window moved. Calls [onCancel] for every slot whose page left the window and has
     * to stop its load, and returns the slots that load again because their page is back in the
     * window. At most one slot per page is returned, so holders that RecyclerView dropped
     * instead of recycling do not each start a load of their own.
     */
    fun <S : LoadSlot> updateForWindow(slots: Collection<S>, onCancel: (S) -> Unit): List<S> {
        val restarts = LinkedHashMap<Path, S>()
        for (slot in slots.toList()) {
            val path = slot.boundPath ?: continue
            if (!isInWindow(path)) {
                if (cancelOutsideWindow(slot)) {
                    onCancel(slot)
                }
            } else if (slot.read?.isCancelled == true && slot.load.phase != LoadPhase.LOADED) {
                // The flag alone does not count: a coroutine of an earlier bind may have set it.
                slot.cancelledOutsideWindow = false
                val previous = restarts[path]
                if (previous == null || (!previous.isAttached && slot.isAttached)) {
                    restarts[path] = slot
                }
            }
        }
        return restarts.values.toList()
    }
}
