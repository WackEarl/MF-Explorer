/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ManagedConnectionCacheTest {
    private class FakeConnection(val id: Int) {
        var open = true
        var closeCount = 0
        fun close() {
            open = false
            closeCount += 1
        }
    }

    @Test
    fun dropAllClosesIdleConnectionImmediately() {
        var nextId = 0
        val cache = ManagedConnectionCache<String, FakeConnection>(
            isOpen = { it.open },
            close = { it.close() }
        )
        val first = cache.use("server", { FakeConnection(++nextId) }) { it }
        assertEquals(0, first.closeCount)

        cache.dropAll()

        assertEquals(1, first.closeCount)
        assertFalse(first.open)
    }

    @Test
    fun dropAllDefersClosingInUseConnectionUntilRelease() {
        var nextId = 0
        val cache = ManagedConnectionCache<String, FakeConnection>(
            isOpen = { it.open },
            close = { it.close() }
        )
        val activeLease = cache.acquire("server") { FakeConnection(++nextId) }
        val active = activeLease.value

        cache.dropAll()
        assertEquals(0, active.closeCount)
        assertTrue(active.open)

        val replacement = cache.use("server", { FakeConnection(++nextId) }) { it }
        assertNotSame(active, replacement)
        assertEquals(0, active.closeCount)

        activeLease.close()
        activeLease.close()
        assertEquals(1, active.closeCount)
        assertFalse(active.open)
        assertEquals(0, replacement.closeCount)
    }

    @Test
    fun dropAllWaitsForAllConcurrentLeasesBeforeClosing() {
        var nextId = 0
        val cache = ManagedConnectionCache<String, FakeConnection>(
            isOpen = { it.open },
            close = { it.close() }
        )
        val lease1 = cache.acquire("server") { FakeConnection(++nextId) }
        val lease2 = cache.acquire("server") { FakeConnection(++nextId) }
        assertSame(lease1.value, lease2.value)
        val conn = lease1.value

        cache.dropAll()
        assertEquals(0, conn.closeCount)

        lease1.close()
        assertEquals(0, conn.closeCount)

        lease2.close()
        assertEquals(1, conn.closeCount)
    }

    /**
     * Creating a connection can take long when the server does not answer. It must not hold the
     * lock of the whole cache, or one silent server blocks the connections to every other server.
     */
    @Test
    fun creatingAConnectionForOneKeyDoesNotBlockAnotherKey() {
        val cache = ManagedConnectionCache<String, FakeConnection>(
            isOpen = { it.open },
            close = { it.close() }
        )
        val creating = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slow = thread(isDaemon = true) {
            cache.acquire("silent") {
                creating.countDown()
                release.await(30, TimeUnit.SECONDS)
                FakeConnection(1)
            }.close()
        }
        assertTrue(creating.await(10, TimeUnit.SECONDS))

        var other: FakeConnection? = null
        val fast = thread(isDaemon = true) {
            other = cache.acquire("other") { FakeConnection(2) }.value
        }
        fast.join(10_000)
        val blocked = fast.isAlive
        release.countDown()
        slow.join(10_000)
        fast.join(10_000)

        assertFalse("another key waited for the connection that was being created", blocked)
        assertEquals(2, other?.id)
    }
}
