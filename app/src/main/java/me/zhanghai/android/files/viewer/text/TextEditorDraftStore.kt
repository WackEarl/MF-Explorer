/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import me.zhanghai.android.files.util.logFailure
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Keeps unsaved editor text in a private file that is excluded from backups, so that it survives
 * the end of the process. The text is too large for the saved instance state.
 */
internal class TextEditorDraftStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, DIRECTORY_NAME)

    fun save(id: String, text: String) {
        if (!isValidId(id)) {
            return
        }
        val temporaryFile = File(directory, id + TEMPORARY_SUFFIX)
        try {
            directory.mkdirs()
            deleteOldFiles(id)
            temporaryFile.writeText(text)
            if (!temporaryFile.renameTo(File(directory, id))) {
                throw IOException("Cannot rename $temporaryFile")
            }
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Cannot save the draft")
            deleteFile(temporaryFile)
        }
    }

    fun load(id: String): String? {
        if (!isValidId(id)) {
            return null
        }
        val file = File(directory, id)
        return try {
            if (file.exists()) file.readText() else null
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Cannot load the draft")
            null
        }
    }

    fun delete(id: String) {
        if (!isValidId(id)) {
            return
        }
        deleteFile(File(directory, id))
        deleteFile(File(directory, id + TEMPORARY_SUFFIX))
    }

    private fun deleteOldFiles(ownId: String) {
        val oldest = System.currentTimeMillis() - MAX_AGE_MILLIS
        directory.listFiles().orEmpty()
            .filter { it.name != ownId && it.lastModified() < oldest }
            .forEach { deleteFile(it) }
    }

    private fun deleteFile(file: File) {
        if (!file.delete() && file.exists()) {
            IOException("Cannot delete $file").logFailure(FAILURE_LOG_TAG, "Cannot delete a draft")
        }
    }

    // The ID comes from the saved instance state and becomes a file name.
    private fun isValidId(id: String): Boolean = ID_REGEX.matches(id)

    private companion object {
        const val DIRECTORY_NAME = "text_editor_drafts"
        const val TEMPORARY_SUFFIX = ".tmp"
        const val FAILURE_LOG_TAG = "TextEditorDraftStore"
        val MAX_AGE_MILLIS = TimeUnit.DAYS.toMillis(7)
        val ID_REGEX = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
