/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy

/**
 * Issue #291: a preload that waited for its viewer turn until it was cancelled logged no turn
 * wait, so its line could not tell a queue behind other pages from a slow server.
 */
class ViewerTurnWaitTimingTest {
    private val lines = mutableListOf<String>()

    private fun timing() = ViewerLoadTiming(
        fileName = { "img.jpg" },
        source = { "nfs" },
        preload = true,
        enabled = true,
        wallClock = { 0L },
        sink = { lines += it }
    )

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

    private fun turnWaitMillis(line: String): Long =
        Regex(""" turnWaitMs=(\d+) """).find(line)?.groupValues?.get(1)?.toLong() ?: 0

    @Test(timeout = 10_000)
    fun aWaitThatIsCancelledIsStillCounted() = runBlocking {
        val priority = ViewerReadPriority()
        val held = priority.acquire(path("selected.jpg"))
        val timing = timing()

        val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
            priority.openSuspending(path("neighbor.jpg"), timing) { ByteArrayInputStream(ByteArray(0)) }
        }
        Thread.sleep(60)
        waiting.cancelAndJoin()
        timing.finish(ViewerLoadTiming.Result.CANCELLED)

        val line = lines.single()
        assertTrue(line, turnWaitMillis(line) >= 50)
        assertEquals(0, priority.waitingCount)
        priority.release(held)
    }

    @Test(timeout = 10_000)
    fun aGrantedWaitIsCountedOnce() = runBlocking {
        val priority = ViewerReadPriority()
        val timing = timing()

        priority.openSuspending(path("selected.jpg"), timing) { ByteArrayInputStream(ByteArray(0)) }
            .close()
        timing.finish(ViewerLoadTiming.Result.OK)

        assertTrue(lines.single(), turnWaitMillis(lines.single()) < 50)
    }
}
