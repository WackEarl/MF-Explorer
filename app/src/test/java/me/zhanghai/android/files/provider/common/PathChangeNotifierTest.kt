/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric only because a failing listener is logged through android.util.Log, which a plain
 * JUnit test cannot call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PathChangeNotifierTest {
    private val added = mutableListOf<PathChangeListener>()
    private val paths: List<Path> = listOf(TestFileSystem("test").path("/a/f.txt"))

    private fun add(listener: PathChangeListener): PathChangeListener {
        PathChangeNotifier.addListener(listener)
        added += listener
        return listener
    }

    @After
    fun tearDown() {
        added.forEach { PathChangeNotifier.removeListener(it) }
    }

    @Test
    fun listenersAreCalledInTheOrderTheyWereAdded() {
        val calls = mutableListOf<String>()
        add { calls += "first" }
        add { calls += "second" }
        add { calls += "third" }

        PathChangeNotifier.notifyPathsChanged(paths)

        assertEquals(listOf("first", "second", "third"), calls)
    }

    @Test
    fun listenersGetThePathsOfTheChange() {
        var received: Collection<Path>? = null
        add { received = it }

        PathChangeNotifier.notifyPathsChanged(paths)

        assertEquals(paths, received)
    }

    @Test
    fun aRemovedListenerIsNotCalledAnymore() {
        val calls = mutableListOf<String>()
        val removed = add { calls += "removed" }
        add { calls += "kept" }
        PathChangeNotifier.removeListener(removed)

        PathChangeNotifier.notifyPathsChanged(paths)

        assertEquals(listOf("kept"), calls)
    }

    @Test
    fun aThrowingListenerDoesNotKeepTheOthersFromBeingTold() {
        val calls = mutableListOf<String>()
        add { calls += "before" }
        add { throw IllegalStateException("listener failed") }
        add { calls += "after" }

        PathChangeNotifier.notifyPathsChanged(paths)

        assertEquals(listOf("before", "after"), calls)
    }
}
