/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Architecture review B-2: runWithCancellationSignal started its work in GlobalScope. The work
 * must belong to the caller and stop when the caller is cancelled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CancellationSignalScopeTest {
    @Test
    fun cancellingTheCallerStopsTheBlockAndCancelsTheSignal() = runBlocking {
        val started = CountDownLatch(1)
        val interrupted = AtomicBoolean()
        val signalCancelled = AtomicBoolean()
        val job = launch(Dispatchers.Default) {
            runWithCancellationSignal { signal ->
                signal.setOnCancelListener { signalCancelled.set(true) }
                started.countDown()
                try {
                    Thread.sleep(20_000)
                } catch (e: InterruptedException) {
                    interrupted.set(true)
                }
            }
        }
        assertTrue(started.await(10, TimeUnit.SECONDS))

        withTimeout(10_000) { job.cancelAndJoin() }

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!(interrupted.get() && signalCancelled.get()) && System.nanoTime() < deadline) {
            delay(10)
        }
        assertTrue("the block was not interrupted", interrupted.get())
        assertTrue("the signal was not cancelled", signalCancelled.get())
    }

    @Test
    fun theResultOfTheBlockIsReturned() = runBlocking {
        val result = runWithCancellationSignal { signal -> if (signal.isCanceled) -1 else 42 }
        assertTrue(result == 42)
    }
}
