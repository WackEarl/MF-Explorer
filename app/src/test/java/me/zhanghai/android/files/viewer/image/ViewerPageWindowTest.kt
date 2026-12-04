/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy

/** The window of the selected page and its two neighbors, and the cancellation of other loads. */
class ViewerPageWindowTest {
    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError(method.name)
            }
        } as Path

    private val pages = (0..5).map { path("$it.jpg") }

    @Test
    fun swipingRightCancelsTheOldPreviousPageAndKeepsTheNeighbors() {
        val window = ViewerPageWindow().apply {
            setPages(pages)
            onPageSelected(2)
        }
        val loads = pages.map { window.newLoad(it) }
        // Pages bound outside the window do not load.
        assertTrue(loads[0].isCancelled)
        assertTrue(loads[4].isCancelled)
        assertFalse(loads[1].isCancelled)

        // Swiped right from 2 to 3: page 1 leaves the window, page 4 enters it.
        window.onPageSelected(3)

        assertTrue(loads[1].isCancelled)
        assertFalse(loads[2].isCancelled)
        assertFalse(loads[3].isCancelled)
        assertTrue(window.newLoad(pages[4]).let { !it.isCancelled })
    }

    @Test
    fun aCancelledLoadStopsReadingItsStreamAtTheNextChunk() {
        val window = ViewerPageWindow().apply {
            setPages(pages)
            onPageSelected(2)
        }
        val load = window.newLoad(pages[1])
        val stream = load.cancellable(ByteArrayInputStream(ByteArray(10) { 7 }))
        assertEquals(7, stream.read())

        window.onPageSelected(3)

        assertThrows(ViewerLoadCancelledException::class.java) { stream.read(ByteArray(4)) }
    }

    @Test
    fun theWindowAtTheEndsOfTheListHasOneNeighbor() {
        val window = ViewerPageWindow().apply {
            setPages(pages)
            onPageSelected(0)
        }
        assertTrue(window.isCurrent(pages[0]))
        assertTrue(window.isNeighbor(pages[1]))
        assertFalse(window.isInWindow(pages[2]))
    }
}
