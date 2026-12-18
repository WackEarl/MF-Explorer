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
}
