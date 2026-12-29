/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.system.OsConstants
import java8.nio.file.FileSystemLoopException
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.nfs.NfsCopyMove
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Copying an NFS link to NFS stops when it leads back, and copies foreign directories. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NfsCopyLoopTest {
    private val nfs = TreeNfs()

    // Client refuses I/O on the main thread, which is the test thread under Robolectric.
    private val io = Executors.newSingleThreadExecutor()

    private val authorities = mutableListOf<Authority>()
    private lateinit var root: NfsPath

    @Before
    fun setUp() {
        // Robolectric does not start AppProvider, which sets it in the app.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        Client.nfsForTest = nfs
        root = newRoot()
        nfs.directory("/a")
        nfs.directory("/z")
    }

    @After
    fun tearDown() {
        authorities.forEach { Client.unpin(it) }
        io.shutdownNow()
        Client.nfsForTest = null
    }

    private fun newRoot(): NfsPath {
        val authority = Authority(
            "nas.example", Authority.PORTMAPPER, "/export/${System.nanoTime()}",
            Authority.DEFAULT_UID, Authority.DEFAULT_GID
        )
        authorities += authority
        Client.pin(authority)
        return authority.createNfsRootPath() as NfsPath
    }

    private fun path(path: String, base: NfsPath = root): NfsPath =
        base.resolve(path.removePrefix("/"))

    /** As the app does it: without following the source. */
    private fun copy(
        source: String,
        target: String,
        replaceExisting: Boolean = false,
        targetRoot: NfsPath = root
    ) {
        val options = CopyOptions(replaceExisting, false, false, true, 0, null)
        try {
            io.submit {
                NfsCopyMove.copy(path(source), path(target, targetRoot), options)
            }.get(30, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun assertLoop(source: String, target: String, replaceExisting: Boolean = false) {
        try {
            copy(source, target, replaceExisting)
            fail("expected a loop")
        } catch (expected: FileSystemLoopException) {
            // Expected.
        }
    }

    @Test
    fun linkToItsOwnDirectoryIsRefused() {
        nfs.link("/a/l", "/a")

        assertLoop("/a/l", "/z/l")

        assertEquals(emptyList<String>(), nfs.madeDirectories)
    }

    @Test
    fun linkToADirectoryFurtherUpIsRefused() {
        nfs.directory("/a/b")
        nfs.link("/a/b/l", "/a")

        assertLoop("/a/b/l", "/z/l")

        assertEquals(emptyList<String>(), nfs.madeDirectories)
    }

    @Test
    fun refusedLinkKeepsTheExistingTarget() {
        nfs.link("/a/l", "/a")
        nfs.file("/z/l")

        assertLoop("/a/l", "/z/l", replaceExisting = true)

        assertTrue("/z/l" in nfs.paths())
        assertEquals(emptyList<String>(), nfs.madeDirectories)
    }

    @Test
    fun linkToADirectoryThatHoldsTheTargetIsRefused() {
        nfs.directory("/b")
        nfs.directory("/b/x")
        nfs.link("/a/l", "/b")

        assertLoop("/a/l", "/b/x/l")

        assertEquals(emptyList<String>(), nfs.madeDirectories)
    }

    @Test
    fun linkBackInsideAFollowedDirectoryIsRefused() {
        nfs.directory("/b")
        nfs.directory("/b/c")
        nfs.link("/b/c/m", "/b/c")
        nfs.link("/a/l", "/b")

        assertLoop("/a/l", "/z/l")

        assertEquals(listOf("/z/l", "/z/l/c"), nfs.madeDirectories)
    }

    @Test
    fun linkToAForeignDirectoryCopiesItsTreeOnce() {
        nfs.directory("/b")
        nfs.file("/b/f")
        nfs.directory("/b/c")
        nfs.file("/b/c/g")
        nfs.link("/a/l", "/b")

        copy("/a/l", "/z/l")

        assertEquals(listOf("/z/l", "/z/l/c", "/z/l/c/g", "/z/l/f"), nfs.pathsBelow("/z"))
        assertEquals(listOf("/z/l", "/z/l/c"), nfs.madeDirectories.sorted())
    }

    @Test
    fun twoLinksToTheSameDirectoryAreBothCopied() {
        nfs.directory("/b")
        nfs.directory("/c")
        nfs.file("/c/f")
        nfs.link("/b/m", "/c")
        nfs.link("/b/n", "/c")
        nfs.link("/a/l", "/b")

        copy("/a/l", "/z/l")

        assertEquals(
            listOf("/z/l", "/z/l/m", "/z/l/m/f", "/z/l/n", "/z/l/n/f"), nfs.pathsBelow("/z")
        )
    }

    @Test
    fun deepTreeBehindALinkIsNotCountedAsLinks() {
        var directory = "/b"
        nfs.directory(directory)
        repeat(45) {
            directory += "/d"
            nfs.directory(directory)
        }
        nfs.link("/a/l", "/b")

        copy("/a/l", "/z/l")

        assertEquals(46, nfs.madeDirectories.size)
    }

    @Test
    fun serverWithoutInodeNumbersStillCopiesTheContent() {
        nfs.sendsInodes = false
        nfs.directory("/b")
        nfs.directory("/b/c")
        nfs.file("/b/c/g")
        nfs.link("/a/l", "/b")

        copy("/a/l", "/z/l")

        assertEquals(listOf("/z/l", "/z/l/c", "/z/l/c/g"), nfs.pathsBelow("/z"))
    }

    @Test
    fun serverWithoutInodeNumbersStopsACycleAtTheLinkLimit() {
        nfs.sendsInodes = false
        nfs.link("/a/l", "/a")

        assertLoop("/a/l", "/z/l")

        assertEquals(40, nfs.madeDirectories.size)
    }

    @Test
    fun sameInodeOnAnotherServerIsNotTheSameDirectory() {
        nfs.directory("/b")
        nfs.file("/b/f")
        nfs.link("/a/l", "/b")
        nfs.giveSameInode("/z", "/b")

        copy("/a/l", "/z/l", targetRoot = newRoot())

        assertEquals(listOf("/z/l", "/z/l/f"), nfs.pathsBelow("/z"))
    }

    private class Node(var inode: Long, val type: Int, val linkTarget: String? = null)

    /** An in-memory tree with links. Every export shows the same tree. Files are empty. */
    private class TreeNfs(
        private val base: ClientSessionTest.FakeNfs = ClientSessionTest.FakeNfs()
    ) : NfsApi by base {
        private val nodes = sortedMapOf<String, Node>()
        private var lastInode = 0L
        private val errno = ThreadLocal<Int>()

        var sendsInodes = true
        val madeDirectories = mutableListOf<String>()

        init {
            add("", OsConstants.S_IFDIR)
        }

        private fun add(path: String, type: Int, linkTarget: String? = null) {
            nodes[path] = Node(++lastInode, type, linkTarget)
        }

        fun directory(path: String) = add(path, OsConstants.S_IFDIR)

        fun file(path: String) = add(path, OsConstants.S_IFREG)

        fun link(path: String, target: String) = add(path, OsConstants.S_IFLNK, target)

        fun giveSameInode(path: String, other: String) {
            nodes.getValue(path).inode = nodes.getValue(other).inode
        }

        fun paths(): Set<String> = nodes.keys

        fun pathsBelow(directory: String): List<String> =
            nodes.keys.filter { it.startsWith("$directory/") }

        /** The path without links; the last name is only followed if [followLast]. */
        private fun resolve(path: ByteArray, followLast: Boolean): String =
            resolve(String(path), followLast)

        private fun resolve(path: String, followLast: Boolean): String {
            val names = path.split('/').filter { it.isNotEmpty() }
            var resolved = ""
            names.forEachIndexed { index, name ->
                resolved = "$resolved/$name"
                val target = nodes[resolved]?.linkTarget
                if (target != null && (followLast || index < names.lastIndex)) {
                    resolved = resolve(target, true)
                }
            }
            return resolved
        }

        private fun values(node: Node): LongArray =
            LongArray(13).also {
                it[1] = node.type.toLong()
                it[11] = 1
                it[12] = if (sendsInodes) node.inode else 0
            }

        private fun failWith(code: Int): Int {
            errno.set(code)
            return -1
        }

        override fun takeErrno(): Int = (errno.get() ?: 0).also { errno.set(0) }

        override fun getError(context: Long): String = "test error"

        override fun stat(context: Long, path: ByteArray, noFollow: Boolean): LongArray? {
            val node = nodes[resolve(path, !noFollow)]
            if (node == null) {
                failWith(OsConstants.ENOENT)
                return null
            }
            return values(node)
        }

        override fun list(
            context: Long,
            path: ByteArray,
            names: ArrayList<ByteArray>,
            stats: ArrayList<LongArray>
        ): Int {
            val prefix = resolve(path, true) + "/"
            nodes.forEach { (child, node) ->
                if (child.startsWith(prefix) && '/' !in child.substring(prefix.length)) {
                    names += child.substring(prefix.length).toByteArray()
                    stats += values(node)
                }
            }
            return 0
        }

        override fun mkdir(context: Long, path: ByteArray, mode: Int): Int {
            // A copy that runs away must end the test instead of filling the memory.
            check(madeDirectories.size < 200) { "runaway copy" }
            val resolved = resolve(path, false)
            if (resolved in nodes) {
                return failWith(OsConstants.EEXIST)
            }
            directory(resolved)
            madeDirectories += resolved
            return 0
        }

        override fun rmdir(context: Long, path: ByteArray): Int = unlink(context, path)

        override fun unlink(context: Long, path: ByteArray): Int {
            nodes.remove(resolve(path, false))
            return 0
        }

        override fun open(context: Long, path: ByteArray, flags: Int, mode: Int): Long {
            val resolved = resolve(path, true)
            if (flags and OsConstants.O_CREAT != 0) {
                file(resolved)
            }
            return base.open(context, path, flags, mode)
        }

        override fun pread(
            context: Long,
            file: Long,
            buffer: ByteArray,
            length: Int,
            offset: Long,
            readMode: Int
        ): Int = 0
    }
}
