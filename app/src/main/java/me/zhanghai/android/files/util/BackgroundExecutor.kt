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

import me.zhanghai.android.files.util.BackgroundExecutor

/**
 * The executor for background work that is started from the main thread, such as loading a file
 * list. It replaces BackgroundExecutor.service, which is deprecated, and has the same
 * sizing: between 2 and 4 core threads depending on the number of processors, a queue of 128,
 * and up to processors * 2 + 1 threads while the queue is full.
 */
object BackgroundExecutor {
    val service: ExecutorService by lazy {
        val cpuCount = Runtime.getRuntime().availableProcessors()
        val corePoolSize = (cpuCount + 1).coerceIn(2, 4)
        val maximumPoolSize = cpuCount * 2 + 1
        val threadNumber = AtomicInteger(1)
        ThreadPoolExecutor(
            corePoolSize, maximumPoolSize, 30, TimeUnit.SECONDS, LinkedBlockingQueue(128)
        ) { runnable ->
            Thread(runnable, "BackgroundExecutor-" + threadNumber.getAndIncrement())
        }.apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
