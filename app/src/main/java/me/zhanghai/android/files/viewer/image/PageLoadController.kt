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
 * The load logic of the image viewer pages that needs no views: which pages failed or timed out,
 * whether a failed page is loaded again, and when a stalled load shows the error page. The
 * adapter applies the results to the views of its holders. Used on the main thread only.
 */
internal class PageLoadController(private val isSelected: (Path) -> Boolean) {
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
}
