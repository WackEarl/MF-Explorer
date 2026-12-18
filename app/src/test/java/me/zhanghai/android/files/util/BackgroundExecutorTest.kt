/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessMode
import java8.nio.file.CopyOption
import java8.nio.file.DirectoryStream
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
import java8.nio.file.LinkOption
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.PathMatcher
import java8.nio.file.WatchService
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileAttribute
import java8.nio.file.attribute.FileAttributeView
import java8.nio.file.attribute.UserPrincipalLookupService
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.filelist.FileListLiveData
import me.zhanghai.android.files.filelist.PinnedShortcutMigration
import me.zhanghai.android.files.provider.common.PathObservable
import me.zhanghai.android.files.provider.common.PathObservableProvider
import me.zhanghai.android.files.storage.LanSmbServerListLiveData
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Architecture review R-3 behavioural tests:
 * - Background LiveData loads run on BackgroundExecutor threads instead of AsyncTask.
 * - LanSmbServerListLiveData runs without spawning a dedicated per-scan FixedThreadPool.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackgroundExecutorTest {
    @Test
    fun tasksRunOnTheBackgroundExecutorThreads() {
        val done = CountDownLatch(1)
        val threadName = AtomicReference("")
        BackgroundExecutor.service.execute {
            threadName.set(Thread.currentThread().name)
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertTrue(
            "expected BackgroundExecutor-* thread, got: ${threadName.get()}",
            threadName.get().startsWith("BackgroundExecutor-")
        )
    }

    @Test
    fun fileListLiveDataLoadsOnBackgroundExecutorNotAsyncTask() {
        val loaded = CountDownLatch(1)
        val workerThreadName = AtomicReference("")

        val fakeProvider = object : FileSystemProvider(), PathObservableProvider {
            override fun observe(path: Path, intervalMillis: Long): PathObservable =
                object : PathObservable {
                    override fun addObserver(observer: () -> Unit) {}
                    override fun removeObserver(observer: () -> Unit) {}
                    override fun close() {}
                }
            override fun getScheme(): String = "fake"
            override fun newFileSystem(uri: URI, env: MutableMap<String, *>): FileSystem =
                throw UnsupportedOperationException()
            override fun getFileSystem(uri: URI): FileSystem = throw UnsupportedOperationException()
            override fun getPath(uri: URI): Path = throw UnsupportedOperationException()
            override fun newByteChannel(
                path: Path,
                options: MutableSet<out OpenOption>,
                vararg attrs: FileAttribute<*>
            ): SeekableByteChannel = throw UnsupportedOperationException()
            override fun newDirectoryStream(
                dir: Path,
                filter: DirectoryStream.Filter<in Path>
            ): DirectoryStream<Path> {
                workerThreadName.set(Thread.currentThread().name)
                loaded.countDown()
                return object : DirectoryStream<Path> {
                    override fun iterator(): MutableIterator<Path> = mutableListOf<Path>().iterator()
                    override fun close() {}
                }
            }
            override fun createDirectory(dir: Path, vararg attrs: FileAttribute<*>) = Unit
            override fun delete(path: Path) = Unit
            override fun copy(source: Path, target: Path, vararg options: CopyOption) = Unit
            override fun move(source: Path, target: Path, vararg options: CopyOption) = Unit
            override fun isSameFile(path: Path, path2: Path): Boolean = false
            override fun isHidden(path: Path): Boolean = false
            override fun getFileStore(path: Path): FileStore = throw UnsupportedOperationException()
            override fun checkAccess(path: Path, vararg modes: AccessMode) = Unit
            override fun <V : FileAttributeView?> getFileAttributeView(
                path: Path,
                type: Class<V>,
                vararg options: LinkOption
            ): V? = null
            override fun <A : BasicFileAttributes?> readAttributes(
                path: Path,
                type: Class<A>,
                vararg options: LinkOption
            ): A = throw UnsupportedOperationException()
            override fun readAttributes(
                path: Path,
                attributes: String,
                vararg options: LinkOption
            ): MutableMap<String, Any> = mutableMapOf()
            override fun setAttribute(
                path: Path,
                attribute: String,
                value: Any,
                vararg options: LinkOption
            ) = Unit
        }

        val fakeFileSystem = object : FileSystem() {
            override fun provider(): FileSystemProvider = fakeProvider
            override fun close() {}
            override fun isOpen(): Boolean = true
            override fun isReadOnly(): Boolean = true
            override fun getSeparator(): String = "/"
            override fun getRootDirectories(): MutableIterable<Path> = mutableListOf()
            override fun getFileStores(): MutableIterable<FileStore> = mutableListOf()
            override fun supportedFileAttributeViews(): MutableSet<String> = mutableSetOf()
            override fun getPath(first: String, vararg more: String): Path =
                throw UnsupportedOperationException()
            override fun getPathMatcher(syntaxAndPattern: String): PathMatcher =
                throw UnsupportedOperationException()
            override fun getUserPrincipalLookupService(): UserPrincipalLookupService =
                throw UnsupportedOperationException()
            override fun newWatchService(): WatchService = throw UnsupportedOperationException()
        }

        val fakePath = Proxy.newProxyInstance(
            Path::class.java.classLoader,
            arrayOf(Path::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getFileSystem" -> fakeFileSystem
                "toString" -> "fake:///test"
                "hashCode" -> 1
                "equals" -> false
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Path

        val liveData = FileListLiveData(fakePath)
        try {
            assertTrue("FileListLiveData did not start loading", loaded.await(10, TimeUnit.SECONDS))
            val name = workerThreadName.get()
            assertFalse("loaded on deprecated AsyncTask thread: $name", name.startsWith("AsyncTask"))
            assertTrue(
                "expected BackgroundExecutor-* thread, got: $name",
                name.startsWith("BackgroundExecutor-")
            )
        } finally {
            liveData.close()
        }
    }

    @Test
    fun lanSmbScanDoesNotSpawnDedicatedFixedThreadPool() {
        val threadsBefore = Thread.getAllStackTraces().keys.map { it.name }.toSet()
        val liveData = LanSmbServerListLiveData()
        try {
            Thread.sleep(250)
            val newThreads = Thread.getAllStackTraces().keys.map { it.name }.toSet() - threadsBefore
            val poolThreads = newThreads.filter { Regex("^pool-\\d+-thread-\\d+$").matches(it) }
            assertTrue(
                "LanSmbServerListLiveData spawned a dedicated thread pool: $poolThreads",
                poolThreads.isEmpty()
            )
        } finally {
            liveData.close()
        }
    }
    @Test
    fun pinnedShortcutMigrationUsesBackgroundExecutorNotAsyncTask() {
        val done = CountDownLatch(1)
        val threadName = AtomicReference("")
        PinnedShortcutMigration.backgroundExecutor.execute {
            threadName.set(Thread.currentThread().name)
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        val name = threadName.get()
        assertFalse("ran on deprecated AsyncTask thread: $name", name.startsWith("AsyncTask"))
        assertTrue(
            "expected BackgroundExecutor-* thread, got: $name",
            name.startsWith("BackgroundExecutor-")
        )
    }
}
