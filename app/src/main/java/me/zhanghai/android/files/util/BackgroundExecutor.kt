/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The executor for background I/O work started from the main thread, such as loading a file list,
 * observing paths, or reading file metadata. It replaces the deprecated
 * AsyncTask.THREAD_POOL_EXECUTOR.
 *
 * Uses up to 64 on-demand daemon threads with core thread timeout so blocked I/O calls cannot
 * starve unrelated background tasks, while idle threads shut down after 30 seconds.
 */
object BackgroundExecutor {
    private const val MAX_POOL_SIZE = 64

    val service: ExecutorService by lazy {
        val threadNumber = AtomicInteger(1)
        ThreadPoolExecutor(
            MAX_POOL_SIZE, MAX_POOL_SIZE, 30, TimeUnit.SECONDS, LinkedBlockingQueue()
        ) { runnable ->
            Thread(runnable, "BackgroundExecutor-" + threadNumber.getAndIncrement()).apply {
                isDaemon = true
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
