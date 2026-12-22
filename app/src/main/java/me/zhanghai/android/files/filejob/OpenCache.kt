/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.Context
import android.os.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.util.logFailure
import java.io.File
import java.io.IOException

/**
 * The folder `open_cache`, where "Open with" puts a copy of a file from a network or an archive
 * for the other app. Nothing reads a copy again, so the copies that are older than a day are
 * deleted when the app starts.
 */
internal object OpenCache {
    const val DIRECTORY_NAME = "open_cache"
    const val MAX_AGE_MILLIS = 24 * 60 * 60 * 1000L
    private const val LOG_TAG = "OpenCache"

    /**
     * The folders that "Open with" may have used: the one in the external cache, if that is
     * mounted, and the one in the internal cache. The user may have switched between them.
     */
    fun directories(context: Context): List<File> =
        listOfNotNull(
            context.externalCacheDir
                ?.takeIf { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED },
            context.cacheDir
        ).map { File(it, DIRECTORY_NAME) }

    /**
     * Cleans the folders of [directories] (the app's own) in the background, so that the start of the app does
     * not wait for it.
     */
    // A cleaning in the background must never end the app, whatever goes wrong.
    @Suppress("TooGenericExceptionCaught")
    fun cleanInBackground() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                for (directory in directories(application)) {
                    clean(directory)
                }
            } catch (e: Exception) {
                e.logFailure(LOG_TAG, "Cannot clean the cache of open with")
            }
        }
    }

    /**
     * Deletes the files below [directory] that were last modified more than [maxAgeMillis]
     * before [nowMillis], and the folders that this leaves empty. [directory] itself stays. A
     * file from the future is not old. What cannot be deleted is logged and skipped.
     */
    fun clean(
        directory: File,
        maxAgeMillis: Long = MAX_AGE_MILLIS,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        cleanChildren(directory, maxAgeMillis, nowMillis)
    }

    /** Returns whether anything below [directory] was deleted. */
    private fun cleanChildren(directory: File, maxAgeMillis: Long, nowMillis: Long): Boolean {
        var deleted = false
        for (child in directory.listFiles().orEmpty()) {
            val old = isOld(child, maxAgeMillis, nowMillis)
            if (child.isDirectory && !isLink(child)) {
                val changed = cleanChildren(child, maxAgeMillis, nowMillis)
                if ((old || changed) && child.list().orEmpty().isEmpty()) {
                    deleted = delete(child) || deleted
                } else {
                    deleted = changed || deleted
                }
            } else if (old) {
                deleted = delete(child) || deleted
            }
        }
        return deleted
    }

    private fun isOld(file: File, maxAgeMillis: Long, nowMillis: Long): Boolean {
        val modified = file.lastModified()
        return modified in 1..nowMillis && nowMillis - modified > maxAgeMillis
    }

    /** A link must not be followed out of the cache: it is deleted itself or left alone. */
    private fun isLink(file: File): Boolean =
        file.canonicalPath != File(file.parentFile?.canonicalFile, file.name).path

    private fun delete(file: File): Boolean {
        if (file.delete()) {
            return true
        }
        IOException("Cannot delete a cached copy").logFailure(LOG_TAG, "Cannot clean the cache")
        return false
    }
}
