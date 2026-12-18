/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.Looper
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.file.MimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.text.Collator
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Architecture review O-1 regression test.
 *
 * Compiles unchanged against the old code: verifies that sorting in FileListAdapter runs off the
 * main thread (and still updates the adapter list and position map on the main thread).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileListAdapterSortingTest {
    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private fun fakePath(name: String): Path {
        lateinit var proxy: Path
        proxy = Proxy.newProxyInstance(
            Path::class.java.classLoader,
            arrayOf(Path::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getFileName" -> proxy
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> args?.firstOrNull() === proxy
                "compareTo" -> name.compareTo(args?.firstOrNull().toString())
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Path
        return proxy
    }

    private fun fakeAttributes(
        lastModifiedSeconds: Long,
        onLastModifiedRead: () -> Unit
    ): BasicFileAttributes = object : BasicFileAttributes {
        override fun lastModifiedTime(): FileTime {
            onLastModifiedRead()
            return FileTime.from(Instant.ofEpochSecond(lastModifiedSeconds))
        }
        override fun lastAccessTime(): FileTime = FileTime.fromMillis(0)
        override fun creationTime(): FileTime = FileTime.fromMillis(0)
        override fun isRegularFile(): Boolean = true
        override fun isDirectory(): Boolean = false
        override fun isSymbolicLink(): Boolean = false
        override fun isOther(): Boolean = false
        override fun size(): Long = 100L
        override fun fileKey(): Any? = null
    }

    private fun fileItem(
        name: String,
        lastModifiedSeconds: Long,
        onLastModifiedRead: () -> Unit
    ): FileItem {
        val path = fakePath(name)
        val attrs = fakeAttributes(lastModifiedSeconds, onLastModifiedRead)
        return FileItem(path, Collator.getInstance().getCollationKey(name), attrs, null, null, false, MimeType.TEXT_PLAIN)
    }

    private fun dummyListener(): FileListAdapter.Listener = object : FileListAdapter.Listener {
        override fun clearSelectedFiles() {}
        override fun selectFile(file: FileItem, selected: Boolean) {}
        override fun selectFiles(files: FileItemSet, selected: Boolean) {}
        override fun openFile(file: FileItem) {}
        override fun openFileWith(file: FileItem) {}
        override fun cutFile(file: FileItem) {}
        override fun copyFile(file: FileItem) {}
        override fun confirmDeleteFile(file: FileItem) {}
        override fun showRenameFileDialog(file: FileItem) {}
        override fun extractFile(file: FileItem) {}
        override fun showCreateArchiveDialog(file: FileItem) {}
        override fun shareFile(file: FileItem) {}
        override fun copyPath(file: FileItem) {}
        override fun addBookmark(file: FileItem) {}
        override fun createShortcut(file: FileItem) {}
        override fun showPropertiesDialog(file: FileItem) {}
    }

    private fun awaitMainCondition(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return true
            Thread.sleep(15)
        }
        shadowOf(Looper.getMainLooper()).idle()
        return condition()
    }

    @Test
    fun sortingRunsOffTheMainThreadAndUpdatesAdapter() {
        val mainThread = Looper.getMainLooper().thread
        val sortThread = AtomicReference<Thread?>(null)
        val recordThread = {
            if (sortThread.get() == null) {
                sortThread.set(Thread.currentThread())
            }
        }

        val adapter = FileListAdapter(dummyListener())
        adapter.sortOptions = FileSortOptions(
            FileSortOptions.By.LAST_MODIFIED,
            FileSortOptions.Order.ASCENDING,
            isDirectoriesFirst = false
        )

        val newer = fileItem("b.txt", 200L, recordThread)
        val older = fileItem("a.txt", 100L, recordThread)
        adapter.replaceListAndIsSearching(listOf(newer, older), isSearching = false, searchDirectory = null)

        assertTrue(
            "adapter did not receive sorted list",
            awaitMainCondition { adapter.itemCount == 2 }
        )
        assertNotNull("comparator was never invoked", sortThread.get())
        assertNotEquals(
            "FileListAdapter sorted on the main thread instead of a background thread",
            mainThread,
            sortThread.get()
        )
        assertEquals(listOf("a.txt", "b.txt"), adapter.list.map { it.name })
        assertEquals(0, adapter.positionOf(older.path))
        assertEquals(1, adapter.positionOf(newer.path))
    }

    /**
     * A folder created with "New folder" is revealed by its position in the adapter. Sorting runs
     * in the background, so the adapter must report when the sorted list is applied; otherwise the
     * new folder is not in the adapter yet and is never scrolled into view.
     */
    @Test
    fun theAdapterReportsWhenTheSortedListIsApplied() {
        val adapter = FileListAdapter(dummyListener())
        adapter.sortOptions = FileSortOptions(
            FileSortOptions.By.NAME,
            FileSortOptions.Order.ASCENDING,
            isDirectoriesFirst = false
        )
        val appliedPositions = mutableListOf<Int>()
        val last = fileItem("zzz.txt", 100L) {}
        adapter.onListApplied = { appliedPositions += adapter.positionOf(last.path) }

        adapter.replaceListAndIsSearching(
            listOf(last, fileItem("a.txt", 100L) {}, fileItem("b.txt", 100L) {}),
            isSearching = false,
            searchDirectory = null
        )
        assertTrue(
            "adapter did not report the applied list",
            awaitMainCondition { appliedPositions.isNotEmpty() }
        )
        assertEquals(listOf(2), appliedPositions)

        // A search result is applied at once and reported as well.
        appliedPositions.clear()
        adapter.replaceListAndIsSearching(
            listOf(last, fileItem("a.txt", 100L) {}),
            isSearching = true,
            searchDirectory = null
        )
        assertEquals(listOf(0), appliedPositions)
    }
}
