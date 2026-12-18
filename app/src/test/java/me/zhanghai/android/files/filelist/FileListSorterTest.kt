/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.asCoroutineDispatcher
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.text.Collator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FileListSorterTest {
    private fun fakeItem(name: String): FileItem {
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
        val attrs = object : BasicFileAttributes {
            override fun lastModifiedTime(): FileTime = FileTime.fromMillis(0)
            override fun lastAccessTime(): FileTime = FileTime.fromMillis(0)
            override fun creationTime(): FileTime = FileTime.fromMillis(0)
            override fun isRegularFile(): Boolean = true
            override fun isDirectory(): Boolean = false
            override fun isSymbolicLink(): Boolean = false
            override fun isOther(): Boolean = false
            override fun size(): Long = 0L
            override fun fileKey(): Any? = null
        }
        return FileItem(
            proxy, Collator.getInstance().getCollationKey(name), attrs, null, null, false,
            MimeType.TEXT_PLAIN
        )
    }

    @Test
    fun latestSortWinsAndStaleResultIsDiscarded() {
        val sortPool = Executors.newFixedThreadPool(2)
        val mainPool = Executors.newSingleThreadExecutor()
        try {
            val sorter = FileListSorter(
                sortDispatcher = sortPool.asCoroutineDispatcher(),
                mainDispatcher = mainPool.asCoroutineDispatcher()
            )
            val firstStarted = CountDownLatch(1)
            val releaseFirst = CountDownLatch(1)
            val secondDelivered = CountDownLatch(1)
            val delivered = mutableListOf<List<String>>()

            val items = listOf(fakeItem("c"), fakeItem("a"), fakeItem("b"))
            sorter.sort(items, Comparator { x, y ->
                firstStarted.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
                x.name.compareTo(y.name)
            }) { result ->
                delivered += result.map { it.name }
            }

            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

            sorter.sort(items, Comparator { x, y -> y.name.compareTo(x.name) }) { result ->
                delivered += result.map { it.name }
                secondDelivered.countDown()
            }

            assertTrue(secondDelivered.await(5, TimeUnit.SECONDS))
            releaseFirst.countDown()
            Thread.sleep(100)

            assertEquals(listOf(listOf("c", "b", "a")), delivered)
        } finally {
            sortPool.shutdownNow()
            mainPool.shutdownNow()
        }
    }

    @Test
    fun cancelPreventsPendingSortFromDelivering() {
        val sortPool = Executors.newSingleThreadExecutor()
        val mainPool = Executors.newSingleThreadExecutor()
        try {
            val sorter = FileListSorter(
                sortDispatcher = sortPool.asCoroutineDispatcher(),
                mainDispatcher = mainPool.asCoroutineDispatcher()
            )
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            var delivered = false

            sorter.sort(listOf(fakeItem("b"), fakeItem("a")), Comparator { x, y ->
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                x.name.compareTo(y.name)
            }) {
                delivered = true
            }

            assertTrue(started.await(5, TimeUnit.SECONDS))
            sorter.cancel()
            release.countDown()
            Thread.sleep(100)

            assertEquals(false, delivered)
        } finally {
            sortPool.shutdownNow()
            mainPool.shutdownNow()
        }
    }
}
