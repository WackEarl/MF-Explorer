/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java8.nio.file.Path
import me.zhanghai.android.files.filelist.FolderPreviewLoader
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.toUserMessage
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Random

abstract class FileJob {
    val id = Random().nextInt()

    internal lateinit var service: FileJobService
        private set

    fun runOn(service: FileJobService) {
        this.service = service
        try {
            run()
            // TODO: Toast
        } catch (e: InterruptedIOException) {
            // TODO
            e.logFailure(FAILURE_LOG_TAG, "File job interrupted")
        } catch (e: Exception) {
            e.logFailure(FAILURE_LOG_TAG, "File job failed")
            service.showToast(e.toUserMessage())
        } finally {
            val affectedPaths = previewCachePathsToInvalidate()
            if (affectedPaths.isNotEmpty()) {
                FolderPreviewLoader.sharedCache.invalidateAffected(affectedPaths)
            }
            onFinished()
            try {
                service.notificationManager.cancel(id)
            } finally {
                FileJobProgress.remove(id)
            }
        }
    }

    @Throws(IOException::class)
    protected abstract fun run()

    /** Paths whose folder preview cache entries (and parent folders) should be invalidated. */
    protected open fun previewCachePathsToInvalidate(): Collection<Path> = emptyList()

    /** Called after [run] ended, whether it succeeded, failed or was interrupted. */
    protected open fun onFinished() {}
}

private const val FAILURE_LOG_TAG = "FileJob"
