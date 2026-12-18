/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.os.Handler
import android.os.Looper
import java8.nio.file.Path

/**
 * Tells whoever started a move to the trash when the job has ended, including after the fallback
 * question was answered. The image viewer uses it to drop an image only once it is really gone.
 * The results are kept until they are taken, so a screen that was recreated meanwhile still
 * learns about them.
 *
 * Only moves that a viewer is waiting for are remembered, see [expect]. Paths that nobody waits
 * for, for example files deleted from the file list, are not kept. An expectation lasts until the
 * viewer takes the result or stops waiting, so a fallback question that stays open for a long
 * time, or a viewer that the system destroys in the background, does not lose the result. At most
 * one path per image deleted from a viewer is kept.
 */
object TrashMoveResults {
    private val finished = mutableSetOf<Path>()
    private val expected = mutableSetOf<Path>()
    private val listeners = mutableSetOf<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Called on the main thread by a viewer before it starts moving [path] to the trash. Only
     * expected paths are remembered when their move ends.
     */
    fun expect(path: Path) {
        expected.add(path)
        finished.remove(path)
    }

    /**
     * Called on the main thread by a viewer that was recreated and still waits for [path]. Unlike
     * [expect], a result that has already arrived is kept.
     */
    fun expectAgain(path: Path) {
        expected.add(path)
    }

    /** Called on the main thread by a viewer that no longer waits for [paths]. */
    fun forget(paths: Collection<Path>) {
        for (path in paths) {
            expected.remove(path)
            finished.remove(path)
        }
    }

    /** Called on the job thread when the move of [paths] has ended. */
    fun onFinished(paths: List<Path>) {
        mainHandler.post {
            for (path in paths) {
                if (path in expected) {
                    finished.add(path)
                }
            }
            listeners.toList().forEach { it() }
        }
    }

    /** Whether the move of [path] has ended since it was last taken. */
    fun takeFinished(path: Path): Boolean {
        val wasFinished = finished.remove(path)
        if (wasFinished) {
            expected.remove(path)
        }
        return wasFinished
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }
}
