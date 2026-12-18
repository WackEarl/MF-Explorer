/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.file.FileItem
import java.util.concurrent.atomic.AtomicLong

/**
 * Sorts file lists off the main thread and delivers only the result of the latest request.
 */
internal class FileListSorter(
    private val sortDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val generation = AtomicLong(0L)
    private var activeJob: Job? = null

    fun sort(
        items: List<FileItem>,
        comparator: Comparator<FileItem>,
        onSorted: (List<FileItem>) -> Unit
    ) {
        val myGeneration = generation.incrementAndGet()
        activeJob?.cancel()
        if (items.size <= 1) {
            activeJob = null
            onSorted(items)
            return
        }
        val snapshot = items.toList()
        activeJob = scope.launch {
            val sorted = withContext(sortDispatcher) {
                snapshot.sortedWith(comparator)
            }
            if (generation.get() == myGeneration) {
                onSorted(sorted)
            }
        }
    }

    fun cancel() {
        generation.incrementAndGet()
        activeJob?.cancel()
        activeJob = null
    }
}
