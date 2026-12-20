/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.widget.Toast
import java.io.IOException
import java.io.InterruptedIOException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.batchrename.BatchRenameConflictDecision
import me.zhanghai.android.files.batchrename.BatchRenameConflictHandler
import me.zhanghai.android.files.batchrename.BatchRenameEntry
import me.zhanghai.android.files.batchrename.BatchRenameExecutor
import me.zhanghai.android.files.batchrename.BatchRenameFileSystem
import me.zhanghai.android.files.batchrename.BatchRenameSummary
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.toUserMessage

/** Renames [paths] to [newNames] (same order), see [BatchRenameExecutor]. */
class BatchRenameFileJob(
    private val paths: List<Path>,
    private val newNames: List<String>
) : FileJob() {
    override fun previewCachePathsToInvalidate(): Collection<Path> = paths

    @Throws(IOException::class)
    override fun run() {
        require(paths.size == newNames.size)
        val parents = mutableMapOf<String, Path>()
        val entries = paths.mapIndexed { index, path ->
            val parent = path.parent
            val key = parent.toUri().toString()
            parents[key] = parent
            BatchRenameEntry(key, path.fileName.toString(), newNames[index])
        }
        val fileSystem = JobFileSystem(parents)
        val executor = BatchRenameExecutor(
            fileSystem, JobConflicts(parents), checkInterrupted = { throwIfInterrupted() }
        )
        val result = executor.execute(entries)
        val summary = BatchRenameSummary.of(result, displayLeftovers(result, parents))
        val error = result.error
        if (error != null) {
            // One message for both: the summary, which names leftover temporary names, and the
            // unexpected error that stopped the batch.
            error.logFailure(FAILURE_LOG_TAG, "Batch rename failed")
            val text = if (summary.isEmpty) {
                error.toUserMessage()
            } else {
                summaryText(summary) + "\n" + error.toUserMessage()
            }
            showToast(text, Toast.LENGTH_LONG)
            return
        }
        when {
            summary.isPlainSuccess -> showToast(
                service.getQuantityString(
                    R.plurals.file_job_batch_rename_done_format, summary.renamed, summary.renamed
                ),
                Toast.LENGTH_SHORT
            )
            !summary.isEmpty -> showToast(summaryText(summary), Toast.LENGTH_LONG)
        }
    }

    /** Leftover temporary names with their folder as the user sees it. */
    private fun displayLeftovers(
        result: me.zhanghai.android.files.batchrename.BatchRenameResult,
        parents: Map<String, Path>
    ): List<String> =
        result.leftoverTemporaryNames.map { leftover ->
            // The longest match, so that a folder wins over a parent folder of the same batch.
            val key = parents.keys.filter { leftover.startsWith("$it/") }.maxByOrNull { it.length }
                ?: return@map leftover
            val folder = parents.getValue(key).toUserFriendlyString().trimEnd('/')
            folder + leftover.removePrefix(key)
        }

    private fun summaryText(summary: BatchRenameSummary): String {
        val parts = mutableListOf<String>()
        if (summary.canceled) {
            parts += getString(R.string.file_job_batch_rename_canceled)
        }
        if (summary.renamed > 0 || parts.isEmpty()) {
            parts += service.getQuantityString(
                R.plurals.file_job_batch_rename_done_format, summary.renamed, summary.renamed
            )
        }
        if (summary.skipped > 0) {
            parts += service.getQuantityString(
                R.plurals.file_job_batch_rename_skipped_format, summary.skipped, summary.skipped
            )
        }
        if (summary.failed > 0) {
            parts += service.getQuantityString(
                R.plurals.file_job_batch_rename_failed_format, summary.failed, summary.failed
            )
        }
        if (summary.notRun > 0) {
            parts += service.getQuantityString(
                R.plurals.file_job_batch_rename_not_run_format, summary.notRun, summary.notRun
            )
        }
        if (summary.leftovers.isNotEmpty()) {
            parts += getString(
                R.string.file_job_batch_rename_leftover_format, summary.leftovers.joinToString(", ")
            )
        }
        return parts.joinToString(", ")
    }

    private class JobFileSystem(private val parents: Map<String, Path>) : BatchRenameFileSystem {
        private fun path(parent: String, name: String): Path = parents.getValue(parent).resolve(name)

        override fun exists(parent: String, name: String): Boolean =
            path(parent, name).exists(LinkOption.NOFOLLOW_LINKS)

        override fun move(parent: String, from: String, to: String) {
            path(parent, from).moveTo(path(parent, to), LinkOption.NOFOLLOW_LINKS,
                java8.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }

        override fun isDirectory(parent: String, name: String): Boolean =
            path(parent, name).isDirectory(LinkOption.NOFOLLOW_LINKS)

        override fun isDirectoryFollowingLinks(parent: String, name: String): Boolean =
            path(parent, name).isDirectory()

        override fun delete(parent: String, name: String) {
            path(parent, name).delete()
        }
    }

    private inner class JobConflicts(private val parents: Map<String, Path>) :
        BatchRenameConflictHandler {
        override fun onConflict(
            parent: String,
            source: String,
            current: String,
            target: String,
            allowReplace: Boolean,
            suggestedName: String
        ): BatchRenameConflictDecision {
            val parentPath = parents.getValue(parent)
            val sourceFile = parentPath.resolve(current).loadFileItem()
            val targetFile = parentPath.resolve(target).loadFileItem()
            val result = showConflictDialog(
                sourceFile, targetFile, CopyMoveType.MOVE, allowReplace, suggestedName
            )
            return when (result.action) {
                FileJobConflictAction.MERGE_OR_REPLACE ->
                    BatchRenameConflictDecision.Replace(result.isAll)
                FileJobConflictAction.RENAME ->
                    BatchRenameConflictDecision.Rename(result.name!!)
                FileJobConflictAction.SKIP -> BatchRenameConflictDecision.Skip(result.isAll)
                FileJobConflictAction.CANCEL, FileJobConflictAction.CANCELED ->
                    BatchRenameConflictDecision.Cancel
            }
        }

        override fun onError(
            parent: String,
            source: String,
            target: String,
            exception: IOException
        ): Boolean {
            val path = parents.getValue(parent).resolve(source)
            val result = showErrorDialog(
                getString(R.string.file_job_rename_error_title_format, source),
                getString(R.string.file_job_rename_error_message_format, target,
                    exception.toUserMessage()),
                getReadOnlyFileStore(path, exception),
                false,
                getString(R.string.retry),
                getString(R.string.skip),
                null
            )
            return when (result.action) {
                FileJobErrorAction.POSITIVE -> true
                FileJobErrorAction.NEGATIVE, FileJobErrorAction.CANCELED -> false
                else -> throw AssertionError(result.action)
            }
        }
    }
}

private const val FAILURE_LOG_TAG = "FileJob"
