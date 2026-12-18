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
 */
object TrashMoveResults {
    private val finished = mutableSetOf<Path>()
    private val listeners = mutableSetOf<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Called on the job thread when the move of [paths] has ended. */
    fun onFinished(paths: List<Path>) {
        mainHandler.post {
            finished.addAll(paths)
            listeners.toList().forEach { it() }
        }
    }

    /** Whether the move of [path] has ended since it was last taken. */
    fun takeFinished(path: Path): Boolean = finished.remove(path)

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }
}
