/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import me.zhanghai.android.files.util.logFailure
import java.util.concurrent.CopyOnWriteArrayList

/** Hears about paths that were changed, see [PathChangeNotifier]. */
fun interface PathChangeListener {
    fun onPathsChanged(paths: Collection<Path>)
}

/**
 * Whoever changes paths (a finished file job, the local watch service) reports them here; whoever
 * keeps data about paths (e.g. the folder preview cache) listens and drops what is out of date.
 * This keeps the layers below from knowing the ones above.
 *
 * Listeners are called one after the other, in the order they were added, on the thread of the
 * caller. A listener that throws is logged and does not keep the others from being told.
 */
object PathChangeNotifier {
    private const val TAG = "PathChangeNotifier"

    private val listeners = CopyOnWriteArrayList<PathChangeListener>()

    fun addListener(listener: PathChangeListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: PathChangeListener) {
        listeners.remove(listener)
    }

    fun notifyPathsChanged(paths: Collection<Path>) {
        for (listener in listeners) {
            try {
                listener.onPathsChanged(paths)
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                e.logFailure(TAG, "A path change listener failed")
            }
        }
    }
}
