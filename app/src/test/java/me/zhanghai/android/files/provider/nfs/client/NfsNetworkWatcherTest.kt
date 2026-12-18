/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lifecycle of the network watcher: what it registers, how events reach the client, and that
 * [NfsNetworkWatcher.stop] leaves neither callbacks nor threads behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NfsNetworkWatcherTest {
    private class Recorder : NfsNetworkListener {
        val events: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val threads: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

        @Volatile
        var failNetworkChange = false

        private fun record(event: String) {
            threads += Thread.currentThread().name
            events += event
        }

        override fun abortSessions(remainingAddresses: List<ByteArray>?) = record("abort")

        override fun onNetworkChanged() {
            record("changed")
            if (failNetworkChange) {
                throw IllegalStateException("boom")
            }
        }

        override fun deletePendingNow() = record("deletes")

        fun count(event: String) = synchronized(events) { events.count { it == event } }

        fun await(event: String, times: Int = 1) {
            await("$times x $event, was $events") { count(event) >= times }
        }
    }

    companion object {
        private val nextId = AtomicInteger()

        private fun await(what: String, condition: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!condition()) {
                check(System.nanoTime() < deadline) { "Timed out: $what" }
                Thread.sleep(10)
            }
        }
    }

    private val id = nextId.incrementAndGet()
    private val workerName = "NfsNetworkWatcherTest-worker-$id"
    private val deleterName = "NfsNetworkWatcherTest-deleter-$id"
    private val recorder = Recorder()
    private lateinit var context: Context
    private lateinit var shadow: ShadowConnectivityManager
    private lateinit var watcher: NfsNetworkWatcher

    private fun threadAlive(name: String) =
        Thread.getAllStackTraces().keys.any { it.isAlive && it.name == name }

    private fun network(netId: Int): Network = ShadowNetwork.newInstance(netId)

    private fun callbacks() = shadow.networkCallbacks.toList()

    private fun available(netId: Int) =
        callbacks().forEach { it.onAvailable(network(netId)) }

    private fun lost(netId: Int) = callbacks().forEach { it.onLost(network(netId)) }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadow = shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        watcher = NfsNetworkWatcher(recorder, workerName, deleterName)
    }

    @After
    fun tearDown() {
        watcher.stop()
    }

    @Test
    fun startRegistersTheCallbacksAndStopRemovesThem() {
        watcher.start(context)
        assertEquals(2, shadow.networkCallbacks.size)
        watcher.stop()
        assertTrue(shadow.networkCallbacks.isEmpty())
    }

    @Test
    fun startingTwiceReplacesTheFirstRegistration() {
        // Before, a second call added a second pair and every event ran twice.
        watcher.start(context)
        watcher.start(context)
        assertEquals(2, shadow.networkCallbacks.size)
        available(1)
        available(2)
        recorder.await("changed")
        recorder.await("deletes")
        Thread.sleep(100)
        assertEquals(1, recorder.count("changed"))
    }

    @Test
    fun aChangedDefaultNetworkDropsContextsThenRunsPendingDeletes() {
        watcher.start(context)
        available(1)
        // The first network is the one the app already runs on.
        assertEquals(0, recorder.count("changed"))
        available(2)
        recorder.await("deletes")
        assertEquals(listOf("changed", "deletes"), recorder.events.toList())
    }

    @Test
    fun aLostDefaultNetworkEndsTheSessionsBeforeTheContextsAreDropped() {
        watcher.start(context)
        available(1)
        lost(1)
        recorder.await("changed")
        // The default callback and the one for all other networks both end sessions.
        assertEquals("abort", recorder.events.first())
        assertEquals(1, recorder.count("changed"))
        assertEquals(0, recorder.count("deletes"))
    }

    @Test
    fun eventsRunOneAtATimeOnTheWorkerThread() {
        watcher.start(context)
        available(1)
        for (netId in 2..6) {
            available(netId)
        }
        recorder.await("changed", 5)
        // Deletes asked for while one is queued are merged, so at least one runs.
        recorder.await("deletes")
        assertEquals(setOf(workerName, deleterName), recorder.threads.toSet())
    }

    @Test
    fun aFailingListenerDoesNotStopLaterEvents() {
        watcher.start(context)
        recorder.failNetworkChange = true
        available(1)
        available(2)
        recorder.await("changed")
        recorder.failNetworkChange = false
        available(3)
        recorder.await("changed", 2)
    }

    @Test
    fun pendingDeletesRunOnTheirOwnWorker() {
        watcher.schedulePendingDeletes()
        recorder.await("deletes")
        assertEquals(setOf(deleterName), recorder.threads.toSet())
    }

    @Test
    fun withoutAnActiveNetworkCallsAreFailedUntilOneIsAvailable() {
        shadow.setActiveNetworkInfo(null)
        watcher.start(context)
        assertFalse(watcher.isNetworkAvailable)
        available(1)
        assertTrue(watcher.isNetworkAvailable)
    }

    @Test
    fun stopEndsTheWorkerThreads() {
        watcher.start(context)
        available(1)
        available(2)
        recorder.await("deletes")
        assertTrue(threadAlive(workerName))
        assertTrue(threadAlive(deleterName))
        watcher.stop()
        await("worker threads gone") { !threadAlive(workerName) && !threadAlive(deleterName) }
    }

    @Test
    fun stopFinishesQueuedEventsAndDropsLaterOnes() {
        watcher.start(context)
        available(1)
        available(2)
        watcher.stop()
        recorder.await("changed")
        // The changed event also queues the pending deletes on their own worker, and they may
        // run after the changed event. stop() has shut both workers down, so their threads end
        // once their queued work is done; joining them waits for exactly that before the
        // snapshot. Otherwise a late "deletes" looks like a later event.
        joinWorkerThreads()
        val before = recorder.events.size
        watcher.schedulePendingDeletes()
        callbacks().forEach { it.onLost(network(2)) }
        // Nothing can run after stop(): a worker that is asked for work again would have to
        // start a new thread first, so no later event can show up.
        joinWorkerThreads()
        assertEquals(recorder.events.toString(), before, recorder.events.size)
        assertFalse(threadAlive(workerName))
        assertFalse(threadAlive(deleterName))
    }

    /** Waits until the worker threads have ended; a thread that has not started counts as ended. */
    private fun joinWorkerThreads() {
        val threads = Thread.getAllStackTraces().keys
        // The worker first: it may still queue the pending deletes on the deleter.
        for (thread in threads.filter { it.name == workerName }) {
            thread.join()
        }
        for (thread in Thread.getAllStackTraces().keys.filter { it.name == deleterName }) {
            thread.join()
        }
    }

    @Test
    fun aDroppedPendingDeleteDoesNotBlockTheNextOneAfterRestart() {
        watcher.start(context)
        watcher.stop()
        watcher.schedulePendingDeletes()
        watcher.start(context)
        watcher.schedulePendingDeletes()
        recorder.await("deletes")
    }

    @Test
    fun theWatcherWorksAgainAfterStop() {
        watcher.start(context)
        watcher.stop()
        watcher.start(context)
        assertEquals(2, shadow.networkCallbacks.size)
        available(1)
        available(2)
        recorder.await("deletes")
    }
}
