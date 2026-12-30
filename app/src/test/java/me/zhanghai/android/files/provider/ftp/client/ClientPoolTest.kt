/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class ClientPoolTest {
    private class FakeClient(val name: String) {
        var connected = true
        var alive = true
        var disconnected = false
        var closed = false
    }

    private val created = mutableListOf<FakeClient>()

    private val pool = ClientPool<String, FakeClient>(
        isConnected = { it.connected },
        disconnect = { it.disconnected = true; it.connected = false },
        isAlive = { it.alive },
        close = { it.closed = true; it.connected = false }
    )

    private fun create(name: String): () -> FakeClient = {
        FakeClient(name).also { created += it }
    }

    @Test
    fun anEmptyPoolCreatesAClient() {
        val client = pool.acquire("a", create("new"))
        assertEquals("new", client.name)
        assertEquals(1, created.size)
    }

    @Test
    fun aReleasedClientIsReused() {
        val first = pool.acquire("a", create("first"))
        pool.release("a", first)

        assertSame(first, pool.acquire("a", create("second")))
        assertEquals(1, created.size)
        assertEquals(0, pool.pooledCount("a"))
    }

    @Test
    fun theClientReleasedLastIsTriedFirst() {
        val first = FakeClient("first")
        val second = FakeClient("second")
        pool.release("a", first)
        pool.release("a", second)

        assertSame(second, pool.acquire("a", create("new")))
        assertSame(first, pool.acquire("a", create("new")))
    }

    @Test
    fun clientsArePooledPerAuthority() {
        pool.release("a", FakeClient("of a"))

        assertEquals("new", pool.acquire("b", create("new")).name)
        assertEquals(1, pool.pooledCount("a"))
    }

    @Test
    fun aDisconnectedPooledClientIsDroppedWithoutLogout() {
        val stale = FakeClient("stale")
        pool.release("a", stale)
        stale.connected = false

        val client = pool.acquire("a", create("new"))

        assertEquals("new", client.name)
        assertEquals(true, stale.disconnected)
        assertEquals(false, stale.closed)
    }

    @Test
    fun aPooledClientThatDoesNotAnswerIsClosedAndTheNextOneIsTried() {
        val good = FakeClient("good")
        val dead = FakeClient("dead")
        pool.release("a", good)
        pool.release("a", dead)
        dead.alive = false

        assertSame(good, pool.acquire("a", create("new")))
        assertEquals(true, dead.closed)
        assertEquals(0, created.size)
    }

    @Test
    fun aDisconnectedClientIsNotPooled() {
        val client = FakeClient("lost")
        client.connected = false

        pool.release("a", client)

        assertEquals(true, client.disconnected)
        assertEquals(0, pool.pooledCount("a"))
    }

    private var nowNanos = 0L

    private val boundedPool = ClientPool<String, FakeClient>(
        isConnected = { it.connected },
        disconnect = { it.disconnected = true; it.connected = false },
        isAlive = { it.alive },
        close = { it.closed = true; it.connected = false },
        maxIdlePerKey = 2,
        idleTimeoutMillis = 1_000,
        clock = { nowNanos }
    )

    @Test
    fun onlyTheNewestIdleClientsUpToTheLimitAreKept() {
        val idle = List(3) { FakeClient("idle $it") }
        idle.forEach { boundedPool.release("a", it) }

        assertEquals(2, boundedPool.pooledCount("a"))
        assertEquals(true, idle[0].closed)
        assertEquals(false, idle[1].closed)
        assertEquals(false, idle[2].closed)
    }

    @Test
    fun theIdleLimitCountsEachAuthoritySeparately() {
        repeat(2) { boundedPool.release("a", FakeClient("a $it")) }
        repeat(2) { boundedPool.release("b", FakeClient("b $it")) }

        assertEquals(2, boundedPool.pooledCount("a"))
        assertEquals(2, boundedPool.pooledCount("b"))
    }

    @Test
    fun aClientThatWasIdleTooLongIsClosedInsteadOfReused() {
        val idle = FakeClient("idle")
        boundedPool.release("a", idle)
        nowNanos += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1_000)

        assertEquals("new", boundedPool.acquire("a", create("new")).name)
        assertEquals(true, idle.closed)
    }

    @Test
    fun aClientThatWasIdleForLessThanTheTimeoutIsReused() {
        val idle = FakeClient("idle")
        boundedPool.release("a", idle)
        nowNanos += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(999)

        assertSame(idle, boundedPool.acquire("a", create("new")))
    }

    @Test
    fun idleClientsAreClosedWithoutAnotherCall() {
        val old = FakeClient("old")
        boundedPool.release("a", old)
        nowNanos += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(500)
        val young = FakeClient("young")
        boundedPool.release("b", young)

        nowNanos += java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(500)
        boundedPool.evictExpired()

        assertEquals(true, old.closed)
        assertEquals(false, young.closed)
        assertEquals(0, boundedPool.pooledCount("a"))
        assertEquals(1, boundedPool.pooledCount("b"))
    }

    @Test
    fun anIdleClientThatWasNotExpiredYetIsClosedByTheNextScheduledRun() {
        val now = AtomicLong()
        val a = FakeClient("a")
        val b = FakeClient("b")
        val latches = mapOf(a to CountDownLatch(1), b to CountDownLatch(1))
        val pool = ClientPool<String, FakeClient>(
            isConnected = { it.connected },
            disconnect = { it.disconnected = true; it.connected = false },
            isAlive = { it.alive },
            close = { it.closed = true; latches.getValue(it).countDown() },
            maxIdlePerKey = 4,
            idleTimeoutMillis = 200,
            clock = { now.get() }
        )
        pool.release("k", a)
        now.set(TimeUnit.MILLISECONDS.toNanos(100))
        pool.release("k", b)
        now.set(TimeUnit.MILLISECONDS.toNanos(200))

        assertTrue(latches.getValue(a).await(3, TimeUnit.SECONDS))
        now.set(TimeUnit.MILLISECONDS.toNanos(400))

        assertTrue(
            "b must be closed by the rescheduled run",
            latches.getValue(b).await(3, TimeUnit.SECONDS)
        )
        assertEquals(0, pool.pooledCount("k"))
    }
}
