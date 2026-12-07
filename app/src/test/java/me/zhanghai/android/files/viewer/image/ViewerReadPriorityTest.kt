/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ViewerReadPriorityTest {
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

    private val stale = path("1.jpg")
    private val selected = path("2.jpg")
    private val other = path("3.jpg")

    @Test(timeout = 10_000)
    fun theSelectedImageGetsTheNextTurnBeforeOlderWaitingReads() = runBlocking {
        val priority = ViewerReadPriority()
        priority.onPageSelected(stale)
        val order = mutableListOf<String>()
        val first = priority.acquire(stale)
        val older = launch { priority.acquire(other); order += "other" }
        yield()
        var selectedTurn: ViewerReadPriority.Turn? = null
        val current = launch { selectedTurn = priority.acquire(selected); order += "selected" }
        yield()
        assertEquals(2, priority.waitingCount)

        // The user swiped on to the image that started waiting last.
        priority.onPageSelected(selected)
        priority.release(first)
        current.join()
        assertEquals(listOf("selected"), order)
        priority.release(selectedTurn!!)
        older.join()
        assertEquals(listOf("selected", "other"), order)
    }

    @Test
    fun aReadOfTheSameImageDoesNotWaitForThePagesOwnTurn() = runBlocking {
        val priority = ViewerReadPriority()
        val page = priority.acquire(selected)
        // E.g. Coil reads the full image while the page still holds its turn.
        val read = priority.acquire(selected)
        priority.release(page)
        var otherStarted = false
        val waiting = launch { priority.acquire(other); otherStarted = true }
        yield()
        assertFalse(otherStarted)
        priority.release(read)
        waiting.join()
        assertTrue(otherStarted)
    }

    @Test
    fun aCancelledWaiterNeverGetsATurn() = runBlocking {
        val priority = ViewerReadPriority()
        val first = priority.acquire(selected)
        var started = false
        val waiting = launch { priority.acquire(stale); started = true }
        yield()
        assertEquals(1, priority.waitingCount)
        waiting.cancelAndJoin()
        assertEquals(0, priority.waitingCount)
        priority.release(first)
        assertFalse(started)
        // The turn is free.
        priority.release(priority.acquire(other))
    }

    @Test
    fun releasingATurnTwiceHandsOverOnlyOnce() = runBlocking {
        val priority = ViewerReadPriority()
        val first = priority.acquire(stale)
        val started = mutableListOf<String>()
        val a = launch { priority.acquire(selected); started += "selected" }
        val b = launch { priority.acquire(other); started += "other" }
        yield()
        priority.release(first)
        priority.release(first)
        yield()
        assertEquals(1, started.size)
        a.cancelAndJoin()
        b.cancelAndJoin()
    }

    @Test
    fun aBlockingReadWaitsForItsTurn() {
        val priority = ViewerReadPriority()
        val first = runBlocking { priority.acquire(selected) }
        val started = CompletableDeferred<Unit>()
        val thread = Thread {
            val turn = priority.acquireBlocking(stale)
            started.complete(Unit)
            priority.release(turn)
        }
        thread.start()
        Thread.sleep(100)
        assertFalse(started.isCompleted)
        priority.release(first)
        thread.join(5000)
        assertTrue(started.isCompleted)
    }

    /** R4: a decoder thread waiting for a turn stops waiting once its image is not shown. */
    @Test
    fun aBlockingWaitForATurnEndsWhenTheImageIsNotShownAnyMore() {
        val priority = ViewerReadPriority()
        val first = runBlocking { priority.acquire(selected) }
        var current = true
        val staleError = CompletableDeferred<Throwable?>()
        val thread = Thread {
            try {
                priority.acquireBlocking(stale) { current }
                staleError.complete(null)
            } catch (e: Throwable) {
                staleError.complete(e)
            }
        }
        thread.start()
        Thread.sleep(100)
        assertFalse(staleError.isCompleted)
        current = false
        thread.join(5000)

        assertTrue(staleError.isCompleted)
        assertTrue(runBlocking { staleError.await() } is StaleDecoderException)
        assertEquals(0, priority.waitingCount)
        // The turn of the selected image was not taken by the stale waiter.
        priority.release(first)
        val next = priority.acquireBlocking(selected)
        priority.release(next)
    }

    @Test
    fun tellsWhetherAReadOfAPathHoldsOrWaitsForTheTurn() = runBlocking {
        val priority = ViewerReadPriority()
        assertFalse(priority.isHoldingOrWaiting(selected))
        val held = priority.acquire(selected)
        val waiting = launch { priority.release(priority.acquire(other)) }
        yield()
        assertTrue(priority.isHoldingOrWaiting(selected))
        assertTrue(priority.isHoldingOrWaiting(other))
        assertFalse(priority.isHoldingOrWaiting(stale))
        priority.release(held)
        waiting.join()
        assertFalse(priority.isHoldingOrWaiting(selected))
        assertFalse(priority.isHoldingOrWaiting(other))
    }
}
