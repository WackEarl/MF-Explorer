/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Architecture review R-3: background work was started on the deprecated
 * AsyncTask.THREAD_POOL_EXECUTOR, and every LAN SMB scan created a 60-thread pool of its own.
 */
class BackgroundExecutorTest {
    private val sources = File("src/main/java/me/zhanghai/android/files")

    @Test
    fun noBackgroundWorkUsesTheAsyncTaskExecutor() {
        val users = sources.walkTopDown().filter { it.extension == "kt" }
            .filter { "AsyncTask.THREAD_POOL_EXECUTOR" in it.readText() }
            .map { it.name }
            .toList()
        assertEquals("files still using AsyncTask.THREAD_POOL_EXECUTOR", emptyList<String>(), users)
    }

    @Test
    fun aLanScanDoesNotCreateItsOwnThreadPool() {
        val scan = File(sources, "storage/LanSmbServerListLiveData.kt").readText()
        assertFalse("the LAN scan still creates a thread pool", "newFixedThreadPool" in scan)
    }

    @Test
    fun tasksRunOnTheBackgroundExecutorThreads() {
        val done = CountDownLatch(1)
        var threadName = ""
        // Looked up by name, so that this test also compiles against the old code.
        val executorClass = Class.forName("me.zhanghai.android.files.util.BackgroundExecutor")
        val instance = executorClass.getField("INSTANCE").get(null)
        val executor = executorClass.getMethod("getService").invoke(instance)
            as java.util.concurrent.Executor
        executor.execute {
            threadName = Thread.currentThread().name
            done.countDown()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertTrue(threadName, threadName.startsWith("BackgroundExecutor-"))
    }
}
