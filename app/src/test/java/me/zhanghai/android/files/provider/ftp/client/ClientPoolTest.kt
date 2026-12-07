/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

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
}
