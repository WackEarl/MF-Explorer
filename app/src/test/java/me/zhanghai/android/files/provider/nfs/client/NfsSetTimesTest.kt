/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.provider.nfs.NfsFileAttributeView
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Which times setting them on an NFS file sends, and when it has to ask the server first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NfsSetTimesTest {
    private val nfs = ClientSessionTest.FakeNfs()

    // Client refuses I/O on the main thread, which is the test thread under Robolectric.
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var authority: Authority
    private lateinit var file: NfsPath

    @Before
    fun setUp() {
        // Robolectric does not start AppProvider, which sets it in the app.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        Client.nfsForTest = nfs
        authority = Authority(
            "nas.example", Authority.PORTMAPPER, "/export/${System.nanoTime()}",
            Authority.DEFAULT_UID, Authority.DEFAULT_GID
        )
        Client.pin(authority)
        file = authority.createNfsRootPath().resolve("a.jpg") as NfsPath
        // Status, mode, size, uid, gid, then access, modification and change time.
        nfs.statValues = longArrayOf(0, 0, 0, 0, 0, 11, 12, 21, 22, 31, 32, 0, 0)
    }

    @After
    fun tearDown() {
        Client.unpin(authority)
        io.shutdownNow()
        Client.nfsForTest = null
    }

    private fun <T> onIo(block: () -> T): T =
        try {
            io.submit(block).get(10, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    private fun setTimes(lastModifiedTime: FileTime?, lastAccessTime: FileTime?) {
        onIo {
            NfsFileAttributeView(file, noFollowLinks = false)
                .setTimes(lastModifiedTime, lastAccessTime, null)
        }
    }

    private fun time(seconds: Long, nanos: Long) =
        FileTime.from(Instant.ofEpochSecond(seconds, nanos))

    @Test
    fun onlyModificationTimeSetsTheAccessTimeToNowWithoutALookup() {
        val start = Instant.now().epochSecond
        setTimes(time(1_000, 123_456_789), null)
        val end = Instant.now().epochSecond

        assertEquals(0, nfs.statCalls.get())
        val times = nfs.times.single()
        val atimeSec = times[0]
        assertTrue("$atimeSec", atimeSec in start..end)
        assertEquals(listOf(1_000L, 123_456_789L), times.drop(2))
    }

    @Test
    fun onlyAccessTimeKeepsTheModificationTimeFromTheServer() {
        setTimes(null, time(2_000, 5))

        assertEquals(1, nfs.statCalls.get())
        assertEquals(listOf(2_000L, 5L, 21L, 22L), nfs.times.single())
    }

    @Test
    fun bothTimesAreSentWithoutALookup() {
        setTimes(time(1_000, 7), time(2_000, 5))

        assertEquals(0, nfs.statCalls.get())
        assertEquals(listOf(2_000L, 5L, 1_000L, 7L), nfs.times.single())
    }

    @Test
    fun noTimeSendsNothing() {
        setTimes(null, null)

        assertEquals(0, nfs.statCalls.get())
        assertEquals(emptyList<List<Long>>(), nfs.times)
    }
}
