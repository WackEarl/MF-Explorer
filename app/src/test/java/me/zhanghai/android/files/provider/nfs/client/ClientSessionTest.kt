/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.system.OsConstants
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Client's mount, abort and close bookkeeping against a fake libnfs. rc2 B5: a copy that lost
 * the network waited for the RPC timeout; review of the fixes: a context whose session is dead
 * lived on for its open files until the process ended.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientSessionTest {
    /** Calls block like a dead socket until [shutdownSocket] ends the session. */
    internal class FakeNfs : NfsApi {
        companion object {
            // Unique across tests: Client is one object for the whole run.
            private val nextContext = AtomicLong(100)
            private val nextFile = AtomicLong(100_000)
        }

        @Volatile
        var lastFile = 0L
        val created: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val destroyed: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        val closedFiles: MutableList<Long> = Collections.synchronizedList(mutableListOf())
        /** Calls on a context after it was destroyed: a use-after-free in the app. */
        val afterDestroy: MutableList<String> = Collections.synchronizedList(mutableListOf())
        private val up = ConcurrentHashMap<Long, Boolean>()
        private val ended = ConcurrentHashMap<Long, CountDownLatch>()
        private val errno = ThreadLocal<Int>()

        @Volatile
        var hangingListContext = 0L
        val listHangs = CountDownLatch(1)

        private fun live(context: Long, call: String) {
            if (context in destroyed) {
                afterDestroy += "$call($context)"
            }
        }

        private fun latch(context: Long) = ended.getOrPut(context) { CountDownLatch(1) }

        private fun fail(context: Long, code: Int = OsConstants.EIO): Int {
            errno.set(code)
            return -1
        }

        /** The error text of the next failures. */
        @Volatile
        var errorText = "nfs_service failed"

        /** Errno that [pread] and [closeFile] fail with; 0 keeps them working. */
        @Volatile
        var preadErrno = 0

        @Volatile
        var closeErrno = 0

        /** Mode and length of every [pread]. */
        val reads: MutableList<Pair<Int, Int>> = Collections.synchronizedList(mutableListOf())

        /** What [fstat] returns. */
        @Volatile
        var fstatValues: LongArray? = null

        override fun takeErrno(): Int = (errno.get() ?: 0).also { errno.set(0) }

        override fun getError(context: Long): String = errorText

        override fun sessionUp(context: Long): Boolean {
            live(context, "sessionUp")
            return up[context] == true
        }

        override fun create(uid: Int, gid: Int, timeoutMs: Int): Long {
            val context = nextContext.incrementAndGet()
            up[context] = true
            created += context
            return context
        }

        override fun setTimeout(context: Long, timeoutMs: Int) {
            live(context, "setTimeout")
        }

        override fun destroy(context: Long) {
            live(context, "destroy")
            destroyed += context
        }

        override fun shutdownSocket(context: Long) {
            live(context, "shutdownSocket")
            up[context] = false
            latch(context).countDown()
        }

        override fun localAddress(context: Long): ByteArray? {
            live(context, "localAddress")
            return if (up[context] == true) byteArrayOf(192.toByte(), 0, 2, 20) else null
        }

        /** Return code of the next mounts; non-zero fails them like an unreachable server. */
        @Volatile
        var mountRc = 0

        override fun mount(
            context: Long,
            host: String,
            exportPath: ByteArray,
            nfsPort: Int,
            mountPort: Int
        ): Int {
            live(context, "mount")
            if (mountRc != 0) {
                errno.set(OsConstants.ETIMEDOUT)
            }
            return mountRc
        }

        override fun open(context: Long, path: ByteArray, flags: Int, mode: Int): Long {
            live(context, "open")
            if (up[context] != true) {
                fail(context)
                return 0L
            }
            return nextFile.incrementAndGet().also { lastFile = it }
        }

        override fun closeFile(context: Long, file: Long): Int {
            live(context, "closeFile")
            closedFiles += file
            return if (closeErrno != 0) fail(context, closeErrno) else 0
        }

        override fun pread(
            context: Long,
            file: Long,
            buffer: ByteArray,
            length: Int,
            offset: Long,
            readMode: Int
        ): Int {
            live(context, "pread")
            reads += readMode to length
            if (preadErrno != 0) {
                return fail(context, preadErrno)
            }
            return if (up[context] == true) length else fail(context)
        }

        override fun pwrite(
            context: Long,
            file: Long,
            buffer: ByteArray,
            length: Int,
            offset: Long
        ): Int = length

        override fun fsync(context: Long, file: Long): Int = 0

        override fun ftruncate(context: Long, file: Long, size: Long): Int = 0

        override fun list(
            context: Long,
            path: ByteArray,
            names: ArrayList<ByteArray>,
            stats: ArrayList<LongArray>
        ): Int {
            live(context, "list")
            if (context == hangingListContext) {
                listHangs.countDown()
                // A real call would wait for the 30 s RPC timeout.
                if (!latch(context).await(30, TimeUnit.SECONDS)) {
                    throw AssertionError("list was not ended by abortSessions")
                }
                return fail(context)
            }
            if (up[context] != true) {
                return fail(context)
            }
            names += "a.zip".toByteArray()
            return 0
        }

        /** What [stat] returns, and how often it was called. */
        @Volatile
        var statValues: LongArray? = null

        val statCalls = AtomicLong()

        /** Access and modification time (seconds, nanoseconds) of every [utimes]. */
        val times: MutableList<List<Long>> = Collections.synchronizedList(mutableListOf())

        override fun stat(context: Long, path: ByteArray, noFollow: Boolean): LongArray? {
            statCalls.incrementAndGet()
            return statValues
        }

        override fun fstat(context: Long, file: Long): LongArray? = fstatValues

        override fun mkdir(context: Long, path: ByteArray, mode: Int): Int = 0

        override fun rmdir(context: Long, path: ByteArray): Int = 0

        override fun unlink(context: Long, path: ByteArray): Int = 0

        override fun rename(context: Long, from: ByteArray, to: ByteArray): Int = 0

        override fun readlink(context: Long, path: ByteArray, out: Array<ByteArray?>): Int = 0

        override fun access(context: Long, path: ByteArray, mode: Int): Int = 0

        override fun chmod(context: Long, path: ByteArray, mode: Int): Int = 0

        override fun chown(context: Long, path: ByteArray, uid: Int, gid: Int): Int = 0

        override fun utimes(
            context: Long,
            path: ByteArray,
            atimeSec: Long,
            atimeNsec: Long,
            mtimeSec: Long,
            mtimeNsec: Long
        ): Int {
            times += listOf(atimeSec, atimeNsec, mtimeSec, mtimeNsec)
            return 0
        }
    }

    private val nfs = FakeNfs()

    // Client refuses I/O on the main thread, which is the test thread under Robolectric.
    private val io = Executors.newSingleThreadExecutor()
    private val io2 = Executors.newSingleThreadExecutor()

    private fun <T> onIo(block: () -> T): T =
        try {
            io.submit(block).get(10, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause!!
        }

    private var root: NfsPath? = null

    private var authority: Authority? = null

    @Before
    fun setUp() {
        // Robolectric does not start AppProvider, which sets it in the app. Client keeps its
        // pending deletes below the app's files.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        Client.nfsForTest = nfs
        // Client is one object for the whole run; one export per test keeps them apart.
        val authority = Authority(
            "nas.example", Authority.PORTMAPPER, "/export/${System.nanoTime()}",
            Authority.DEFAULT_UID, Authority.DEFAULT_GID
        )
        this.authority = authority
        // As an open file system does; otherwise every idle context is freed after its call.
        Client.pin(authority)
        root = authority.createNfsRootPath() as NfsPath
    }

    @After
    fun tearDown() {
        Client.unpin(authority!!)
        io.shutdownNow()
        io2.shutdownNow()
        Client.nfsForTest = null
    }

    /** Drops the test's pin and the one of the file system that [root] opened. */
    private fun unpinAll() {
        repeat(2) { Client.unpin(authority!!) }
    }

    private fun openFile(): Long {
        onIo {
            Client.openByteChannel(
                root!!.resolve("a.zip") as NfsPath, OsConstants.O_RDONLY, 0, append = false,
                deleteOnClose = false
            )
        }
        return nfs.lastFile
    }

    @Test
    fun abortEndsABlockedCallAtOnceAndTheNextCallRemounts() {
        // Mount, then make the next list hang on that session like a dead socket.
        onIo { Client.list(root!!) }
        val first = nfs.created.last()
        nfs.hangingListContext = first
        val listing = io2.submit<List<NfsPath>> { Client.list(root!!) }
        assertTrue(nfs.listHangs.await(5, TimeUnit.SECONDS))

        val start = System.nanoTime()
        // The network is gone and no other one is left.
        Client.abortSessions(emptyList())
        // The list is replayed on a fresh context, without waiting for the RPC timeout.
        val children = listing.get(5, TimeUnit.SECONDS)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
        assertEquals(listOf("a.zip"), children.map { it.fileName.toString() })
        assertEquals(2, nfs.created.size)
        assertTrue("idle dead context must be destroyed", first in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun abortKeepsASessionOnANetworkThatIsStillUp() {
        onIo { Client.list(root!!) }
        val context = nfs.created.last()
        // Mobile data went away; the NAS session runs over the Wi-Fi address that is still up.
        Client.abortSessions(listOf(byteArrayOf(192.toByte(), 0, 2, 20)))
        assertTrue(nfs.sessionUp(context))
        onIo { Client.list(root!!) }
        assertEquals("no remount for a session that was kept", listOf(context), nfs.created)
    }

    @Test
    fun deadContextWithAnOpenFileIsDestroyedAndItsHandleFailsWithEio() {
        val file = openFile()
        val context = nfs.created.last()
        Client.abortSessions(emptyList())
        Client.onNetworkChanged()
        assertTrue("dead context must not wait for its open file", context in nfs.destroyed)

        try {
            onIo { Client.pread(root!!, file, ByteArray(16), 0, NfsReadMode.BULK) }
            fail("read on a destroyed context")
        } catch (e: ClientException) {
            assertEquals(OsConstants.EIO, e.errno)
        }
        try {
            onIo { Client.closeFile(root!!, file, deleteOnClose = false) }
            fail("close on a destroyed context reports the lost connection")
        } catch (e: ClientException) {
            assertEquals(OsConstants.EIO, e.errno)
        }
        assertFalse("nothing may pass the handle to libnfs again", file in nfs.closedFiles)
        assertEquals(emptyList<String>(), nfs.afterDestroy)

        // New calls get a fresh context.
        onIo { Client.list(root!!) }
        assertEquals(2, nfs.created.size)
    }

    @Test
    fun liveRetiredContextKeepsServingItsOpenFileUntilClosed() {
        val file = openFile()
        val context = nfs.created.last()
        // Default network replaced, the old session still works (e.g. Wi-Fi to Wi-Fi).
        Client.onNetworkChanged()
        assertFalse(context in nfs.destroyed)
        assertEquals(16, onIo { Client.pread(root!!, file, ByteArray(16), 0, NfsReadMode.BULK) })
        onIo { Client.list(root!!) }
        assertEquals("new calls mount a fresh context", 2, nfs.created.size)

        onIo { Client.closeFile(root!!, file, deleteOnClose = false) }
        assertTrue(file in nfs.closedFiles)
        assertTrue("last close frees the retired context", context in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun transportFailureOnADeadSessionDestroysTheDetachedContext() {
        val file = openFile()
        val context = nfs.created.last()
        Client.onNetworkChanged()
        // libnfs gave up reconnecting: no session any more.
        nfs.shutdownSocket(context)
        try {
            onIo { Client.pread(root!!, file, ByteArray(16), 0, NfsReadMode.BULK) }
            fail("read without a session")
        } catch (e: ClientException) {
            assertTrue(e.isTransportFailure())
        }
        assertTrue(context in nfs.destroyed)
        // The close only books the handle.
        try {
            onIo { Client.closeFile(root!!, file, deleteOnClose = false) }
        } catch (e: ClientException) {
            assertEquals(OsConstants.EIO, e.errno)
        }
        assertFalse(file in nfs.closedFiles)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    // Characterization of the context lifecycle: connect, reconnect, error, close.

    @Test
    fun transportFailureOnAReplayableCallRemountsAndReplaysIt() {
        onIo { Client.list(root!!) }
        val first = nfs.created.last()
        // libnfs gave up reconnecting: the session is gone.
        nfs.shutdownSocket(first)
        val children = onIo { Client.list(root!!) }
        assertEquals(listOf("a.zip"), children.map { it.fileName.toString() })
        assertEquals(2, nfs.created.size)
        assertTrue("idle dead context must be destroyed", first in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun transportFailureOnANonReplayableCallFailsAndTheNextCallRemounts() {
        onIo { Client.list(root!!) }
        val first = nfs.created.last()
        nfs.shutdownSocket(first)
        try {
            onIo { Client.mkdir(root!!.resolve("d") as NfsPath, 0x1ed) }
            fail("mkdir is not replayed")
        } catch (e: ClientException) {
            assertTrue(e.isTransportFailure())
        }
        assertEquals("no replay for a non-idempotent call", 1, nfs.created.size)
        assertTrue(first in nfs.destroyed)
        onIo { Client.list(root!!) }
        assertEquals(2, nfs.created.size)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun failedMountDestroysItsContextAndIsNotKept() {
        nfs.mountRc = -1
        try {
            onIo { Client.list(root!!) }
            fail("mount failed")
        } catch (e: ClientException) {
            assertEquals(OsConstants.ETIMEDOUT, e.errno)
        }
        val failed = nfs.created.last()
        assertTrue(failed in nfs.destroyed)
        nfs.mountRc = 0
        onIo { Client.list(root!!) }
        assertEquals(2, nfs.created.size)
        assertFalse(nfs.created.last() in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun idleContextIsReusedWhileTheFileSystemIsPinned() {
        onIo { Client.list(root!!) }
        onIo { Client.list(root!!) }
        assertEquals(1, nfs.created.size)
        assertEquals(emptyList<Long>(), nfs.destroyed)
    }

    @Test
    fun unpinFreesAnIdleContext() {
        onIo { Client.list(root!!) }
        val context = nfs.created.last()
        unpinAll()
        assertTrue(context in nfs.destroyed)
        // tearDown unpins once more.
        Client.pin(authority!!)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun unpinKeepsAContextWithAnOpenFileUntilItsLastClose() {
        val file = openFile()
        val context = nfs.created.last()
        unpinAll()
        assertFalse(context in nfs.destroyed)
        assertEquals(16, onIo { Client.pread(root!!, file, ByteArray(16), 0, NfsReadMode.BULK) })
        onIo { Client.closeFile(root!!, file, deleteOnClose = false) }
        assertTrue(file in nfs.closedFiles)
        assertTrue(context in nfs.destroyed)
        Client.pin(authority!!)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    private fun suffix() = "(as UID ${authority!!.uid}, GID ${authority!!.gid})"

    @Test
    fun accessDeniedOnAnOpenFileNamesTheIdentity() {
        val file = openFile()
        nfs.errorText = "NFS3ERR_ACCES"
        nfs.preadErrno = OsConstants.EACCES
        try {
            onIo { Client.pread(root!!, file, ByteArray(16), 0, NfsReadMode.BULK) }
            fail("read was refused")
        } catch (e: ClientException) {
            assertEquals(OsConstants.EACCES, e.errno)
            assertTrue(e.message!!, e.message!!.endsWith(suffix()))
        }
    }

    @Test
    fun otherErrorsOnAnOpenFileHaveNoIdentityHint() {
        val file = openFile()
        nfs.preadErrno = OsConstants.EIO
        try {
            onIo { Client.pread(root!!, file, ByteArray(16), 0, NfsReadMode.BULK) }
            fail("read failed")
        } catch (e: ClientException) {
            assertEquals(OsConstants.EIO, e.errno)
            assertFalse(e.message!!, e.message!!.contains("(as UID"))
        }
    }

    @Test
    fun accessDeniedOnCloseNamesTheIdentityAndStillDropsTheHandle() {
        val file = openFile()
        nfs.errorText = "NFS3ERR_ACCES"
        nfs.closeErrno = OsConstants.EACCES
        try {
            onIo { Client.closeFile(root!!, file, deleteOnClose = false) }
            fail("close was refused")
        } catch (e: ClientException) {
            assertEquals(OsConstants.EACCES, e.errno)
            assertTrue(e.message!!, e.message!!.endsWith(suffix()))
        }
        // The handle is gone: unpinning frees the context and nothing touches it afterwards.
        nfs.closeErrno = 0
        unpinAll()
        assertTrue(nfs.created.last() in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun closingAHandleTwiceCountsItOnce() {
        val first = openFile()
        val second = openFile()
        val context = nfs.created.last()
        assertEquals("both files share the context", 1, nfs.created.size)
        onIo { Client.closeFile(root!!, first, deleteOnClose = false) }
        try {
            onIo { Client.closeFile(root!!, first, deleteOnClose = false) }
            fail("second close of the same handle")
        } catch (e: ClientException) {
            assertEquals(OsConstants.EIO, e.errno)
        }
        // Retired with the second file still open: kept for it.
        Client.onNetworkChanged()
        assertFalse(context in nfs.destroyed)
        onIo { Client.closeFile(root!!, second, deleteOnClose = false) }
        assertTrue(context in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun networkChangeDuringACallReplacesTheContextAfterIt() {
        onIo { Client.list(root!!) }
        val first = nfs.created.last()
        nfs.hangingListContext = first
        val listing = io2.submit<List<NfsPath>> { Client.list(root!!) }
        assertTrue(nfs.listHangs.await(5, TimeUnit.SECONDS))
        // The call holds the mount lock: the context is only marked.
        Client.onNetworkChanged()
        assertFalse(first in nfs.destroyed)
        // The hanging call fails in transport and is replayed on a new context.
        nfs.shutdownSocket(first)
        val children = listing.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("a.zip"), children.map { it.fileName.toString() })
        assertEquals(2, nfs.created.size)
        assertTrue(first in nfs.destroyed)
        assertEquals(emptyList<String>(), nfs.afterDestroy)
    }

    @Test
    fun logcatDoesNotContainTheHostOrExport() {
        ShadowLog.clear()
        onIo { Client.list(root!!) }
        Client.onNetworkChanged()
        val logs = ShadowLog.getLogsForTag("NfsClient")
        assertTrue("expected NFS client log lines", logs.isNotEmpty())
        val text = logs.joinToString("\n") { it.msg.orEmpty() }
        assertFalse(text, "nas.example" in text)
        assertFalse(text, "/export/" in text)
    }
}
