/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The executor for background I/O work started from the main thread, such as loading a file list,
 * observing paths, or reading file metadata. It replaces the deprecated
 * AsyncTask.THREAD_POOL_EXECUTOR.
 *
 * Uses a cached pool of daemon threads so idle threads are reused and shut down after 60 seconds,
 * while slow or blocked I/O operations cannot starve unrelated background tasks.
 */
object BackgroundExecutor {
    val service: ExecutorService by lazy {
        val threadNumber = AtomicInteger(1)
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "BackgroundExecutor-" + threadNumber.getAndIncrement()).apply {
                isDaemon = true
            }
        }
    }
}
