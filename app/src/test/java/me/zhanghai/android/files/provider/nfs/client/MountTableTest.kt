/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc2 B3: after airplane mode a context with a file still open stayed the current one, so every
 * listing went to the dead socket until the app was restarted.
 */
class MountTableTest {
    private class FakeMount(authority: String) : MountTable.State<String>(authority)

    private val table = MountTable<String, FakeMount>()

    private fun FakeMount.open(file: Long) {
        files++
        table.addHandle(file, this)
    }

    /** As Client.closeFile books it, also when the close itself failed. */
    private fun FakeMount.close(file: Long) {
        if (table.removeHandle(file, this) && files > 0) {
            files--
        }
    }

    @Test
    fun staleContextWithOpenFileIsDetachedForNewCalls() {
        val old = table.install(FakeMount("nas"))
        old.open(1L)

        assertFalse("destroy must wait for the open file", table.retire(old))
        assertTrue(old.detached)
        assertNull("new calls must mount a fresh context", table.current("nas"))

        val fresh = table.install(FakeMount("nas"))
        assertSame(fresh, table.current("nas"))
        // The open handle still runs on the context that opened it.
        assertSame(old, table.mountFor(1L))
    }

    @Test
    fun detachedContextIsDroppedWhenItsLastFileCloses() {
        table.pin("nas")
        val old = table.install(FakeMount("nas"))
        old.open(1L)
        old.open(2L)
        table.retire(old)
        table.install(FakeMount("nas"))

        old.close(1L)
        assertFalse(table.canDrop(old))
        old.close(2L)
        assertTrue("a pin of the new context must not keep the old one", table.canDrop(old))
        assertNull(table.mountFor(2L))
    }

    @Test
    fun idleContextIsDestroyedAtOnce() {
        val mount = table.install(FakeMount("nas"))
        assertTrue(table.retire(mount))
        assertNull(table.current("nas"))
    }

    @Test
    fun retiringADetachedContextDoesNotRemoveItsSuccessor() {
        val old = table.install(FakeMount("nas"))
        old.open(1L)
        table.retire(old)
        val fresh = table.install(FakeMount("nas"))
        old.close(1L)
        table.retire(old)
        assertSame(fresh, table.current("nas"))
    }

    @Test
    fun pinnedCurrentContextIsKept() {
        table.pin("nas")
        val mount = table.install(FakeMount("nas"))
        assertFalse(table.canDrop(mount))
        assertSame(mount, table.unpin("nas"))
        assertTrue(table.canDrop(mount))
    }

    @Test
    fun currentContextWithOpenFileIsKept() {
        val mount = table.install(FakeMount("nas"))
        mount.open(1L)
        assertFalse(table.canDrop(mount))
    }

    @Test
    fun secondInstallReturnsTheFirst() {
        val first = table.install(FakeMount("nas"))
        val second = FakeMount("nas")
        assertSame(first, table.install(second))
        assertEquals(listOf(first), table.currentMounts())
    }

    @Test
    fun serversAreIndependent() {
        val a = table.install(FakeMount("a"))
        val b = table.install(FakeMount("b"))
        table.retire(a)
        assertNull(table.current("a"))
        assertSame(b, table.current("b"))
    }

    @Test
    fun closingAHandleKeepsTheSamePointerOpenedOnAnotherContext() {
        val old = table.install(FakeMount("nas"))
        old.open(1L)
        table.retire(old)
        val fresh = table.install(FakeMount("nas"))
        // nfs_close freed the handle and the other context's open got the same address
        // before the close was booked.
        fresh.open(1L)
        old.close(1L)
        assertSame(fresh, table.mountFor(1L))
    }

    @Test
    fun allMountsIncludesDetachedContextsOnce() {
        // A lost network must also end the session a copy still has open on a retired context.
        val old = table.install(FakeMount("nas"))
        old.open(1L)
        old.open(2L)
        table.retire(old)
        val fresh = table.install(FakeMount("nas"))
        fresh.open(3L)
        val all = table.allMounts()
        assertEquals(2, all.size)
        assertTrue(all.contains(old))
        assertTrue(all.contains(fresh))
    }

    @Test
    fun secondCloseOfTheSameHandleIsCountedOnce() {
        val old = table.install(FakeMount("nas"))
        old.open(1L)
        old.open(2L)
        table.retire(old)
        old.close(1L)
        // A close that threw is retried by the channel, or reaches here twice.
        old.close(1L)
        assertEquals(1, old.files)
        assertFalse("handle 2 is still open", table.canDrop(old))
        old.close(2L)
        assertTrue(table.canDrop(old))
    }

    @Test
    fun lifecycleOnlyMovesForward() {
        val mount = FakeMount("nas")
        assertEquals(MountTable.Phase.ACTIVE, mount.phase)
        assertTrue(mount.alive)
        assertFalse(mount.stale)

        assertTrue(mount.advanceTo(MountTable.Phase.DETACHED, nowNanos = 42L))
        assertFalse("no way back into service", mount.markStale())
        assertEquals(MountTable.Phase.DETACHED, mount.phase)
        assertTrue(mount.stale)
        assertTrue(mount.detached)
        assertTrue(mount.alive)

        assertTrue(mount.advanceTo(MountTable.Phase.DESTROYED))
        assertFalse(mount.advanceTo(MountTable.Phase.DETACHED))
        assertFalse(mount.alive)
        assertEquals("detach time is kept from the first detach", 42L, mount.detachedAtNanos)
    }

    @Test
    fun staleContextIsStillCurrentAndNotDetached() {
        val mount = table.install(FakeMount("nas"))
        assertTrue(mount.markStale())
        assertFalse("marking twice is a no-op", mount.markStale())
        assertSame(mount, table.current("nas"))
        assertFalse(mount.detached)
        assertEquals(0L, mount.detachedAtNanos)
    }

    @Test
    fun retireDetachesAndRecordsWhen() {
        val mount = table.install(FakeMount("nas"))
        mount.open(1L)
        table.retire(mount)
        assertEquals(MountTable.Phase.DETACHED, mount.phase)
        assertTrue(mount.detachedAtNanos != 0L)
        // A second retire, e.g. by a call that still saw it current, changes nothing.
        val detachedAt = mount.detachedAtNanos
        assertFalse(table.retire(mount))
        assertEquals(detachedAt, mount.detachedAtNanos)
    }

    @Test
    fun abortedSessionMarksTheContextStale() {
        val mount = FakeMount("nas")
        mount.abortSession()
        assertTrue(mount.sessionAborted)
        assertEquals(MountTable.Phase.STALE, mount.phase)
    }

    @Test
    fun concurrentTransitionsEndInTheFurthestPhase() {
        repeat(200) {
            val mount = FakeMount("nas")
            val threads = listOf(
                MountTable.Phase.STALE, MountTable.Phase.DESTROYED, MountTable.Phase.DETACHED
            ).map { target -> Thread { mount.advanceTo(target) } }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            assertEquals(MountTable.Phase.DESTROYED, mount.phase)
            assertTrue(mount.detachedAtNanos != 0L)
        }
    }
}
