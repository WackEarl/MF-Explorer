/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.IOException
import java.io.InterruptedIOException
import java8.nio.file.FileVisitResult
import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.SimpleFileVisitor
import java8.nio.file.StandardCopyOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.filejob.CopyMoveType
import me.zhanghai.android.files.filejob.deleteRecursivelyWithPrompts
import me.zhanghai.android.files.filejob.FileJob
import me.zhanghai.android.files.filejob.FileJobConflictAction
import me.zhanghai.android.files.filejob.FileJobErrorAction
import me.zhanghai.android.files.filejob.getFileName
import me.zhanghai.android.files.filejob.getReadOnlyFileStore
import me.zhanghai.android.files.filejob.getString
import me.zhanghai.android.files.filejob.showConflictDialog
import me.zhanghai.android.files.filejob.showErrorDialog
import me.zhanghai.android.files.filejob.showToast
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.toUserMessage
import me.zhanghai.android.files.util.valueCompat

/** What to do with files the user deleted. */
object Trash {
    /** Whether a delete from the UI should go to the trash. */
    fun isEnabled(): Boolean = Settings.TRASH_ENABLED.valueCompat
}

/**
 * Moves files to the trash of their storage. A file that cannot be moved there, for example
 * because the storage root is read-only or the rename is not supported, is never deleted
 * silently: the user is asked whether to delete it permanently.
 */
class MoveToTrashJob(private val paths: List<Path>) : FileJob() {
    override fun previewCachePathsToInvalidate(): Collection<Path> = paths

    @Throws(IOException::class)
    override fun run() {
        var deleteAllPermanently = false
        var moved = 0
        for (path in paths) {
            val root = TrashLocations.storageRootOf(path)
            val result = if (root != null) {
                TrashStore(root).moveToTrash(path)
            } else {
                TrashStore.MoveResult.NotMoved(IOException("This location has no trash"))
            }
            when (result) {
                is TrashStore.MoveResult.Moved -> moved++
                is TrashStore.MoveResult.NotMoved -> {
                    result.cause.logFailure(TAG, "Cannot move to the trash")
                    var deletePermanently = deleteAllPermanently
                    if (!deletePermanently) {
                        val (answer, all) = askDeletePermanently(path, result.cause)
                        deletePermanently = answer
                        if (answer && all) {
                            deleteAllPermanently = true
                        }
                    }
                    if (deletePermanently) {
                        deleteRecursivelyWithPrompts(path)
                    }
                }
            }
        }
        if (moved > 0) {
            showToast(service.getQuantityString(R.plurals.trash_moved_format, moved, moved))
        }
    }

    override fun onFinished() {
        TrashMoveResults.onFinished(paths)
    }

    /** Returns whether to delete permanently, and whether that applies to all remaining files. */
    @Throws(InterruptedIOException::class)
    private fun askDeletePermanently(path: Path, cause: IOException): Pair<Boolean, Boolean> {
        val result = showErrorDialog(
            getString(R.string.trash_cannot_move_title),
            getString(
                R.string.trash_cannot_move_message_format, getFileName(path),
                cause.toUserMessage()
            ),
            getReadOnlyFileStore(path, cause),
            true,
            getString(R.string.trash_delete_permanently),
            getString(R.string.skip),
            getString(android.R.string.cancel)
        )
        return when (result.action) {
            FileJobErrorAction.POSITIVE -> true to result.isAll
            FileJobErrorAction.NEGATIVE, FileJobErrorAction.CANCELED -> false to false
            FileJobErrorAction.NEUTRAL -> throw InterruptedIOException()
        }
    }

    companion object {
        private const val TAG = "MoveToTrashJob"
    }
}

/** Restores entries of the trash of [storageRoot] to their original locations. */
class RestoreFromTrashJob(
    private val storageRoot: Path,
    private val containers: List<Path>
) : FileJob() {
    override fun previewCachePathsToInvalidate(): Collection<Path> = listOf(storageRoot)

    @Throws(IOException::class)
    override fun run() {
        val store = TrashStore(storageRoot)
        val entries = store.list().filter { it.container in containers }
        var unknown = 0
        for (entry in entries) {
            val target = when (val prepared = try {
                store.prepareRestore(entry)
            } catch (e: IOException) {
                e.logFailure(TAG, "Cannot prepare the restore")
                showToast(
                    getString(R.string.trash_restore_error_format, entry.name, e.toUserMessage())
                )
                continue
            }) {
                is TrashStore.RestoreTarget.Ready -> prepared.target
                TrashStore.RestoreTarget.Unknown -> {
                    unknown++
                    continue
                }
            }
            try {
                if (restore(entry.item, target)) {
                    store.removeRestoredContainer(entry)
                }
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                e.logFailure(TAG, "Cannot restore from the trash")
                showToast(
                    getString(R.string.trash_restore_error_format, entry.name, e.toUserMessage())
                )
            }
        }
        if (unknown > 0) {
            showToast(service.getQuantityString(R.plurals.trash_restore_unknown_format, unknown, unknown))
        }
    }

    /** Moves [source] to [target]; a name conflict is resolved with the usual conflict dialog. */
    @Throws(IOException::class)
    private fun restore(source: Path, target: Path): Boolean {
        var target = target
        while (true) {
            if (!target.exists(LinkOption.NOFOLLOW_LINKS)) {
                source.moveTo(target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE)
                return true
            }
            val sourceFile = source.loadFileItem()
            val targetFile = target.loadFileItem()
            val sourceIsDirectory = sourceFile.attributesNoFollowLinks.isDirectory
            val targetIsDirectory = targetFile.attributesNoFollowLinks.isDirectory
            val isMerge = sourceIsDirectory && targetIsDirectory
            val result = showConflictDialog(sourceFile, targetFile, CopyMoveType.MOVE)
            when (result.action) {
                FileJobConflictAction.MERGE_OR_REPLACE -> {
                    if (isMerge) {
                        mergeDirectories(source, target)
                        return !source.exists(LinkOption.NOFOLLOW_LINKS)
                    } else if (!isRestoreTypeConflict(sourceIsDirectory, targetIsDirectory)) {
                        source.moveTo(
                            target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                        )
                        return true
                    } else {
                        // A file and a folder cannot replace each other. Say so and ask again,
                        // so the user can rename or skip instead of nothing happening.
                        showToast(
                            getString(R.string.trash_restore_type_conflict_format, getFileName(target))
                        )
                        continue
                    }
                }
                FileJobConflictAction.RENAME -> target = target.resolveSibling(result.name)
                FileJobConflictAction.SKIP, FileJobConflictAction.CANCELED -> return false
                FileJobConflictAction.CANCEL -> throw InterruptedIOException()
            }
        }
    }

    @Throws(IOException::class)
    private fun mergeDirectories(source: Path, target: Path) {
        val children = source.newDirectoryStream().use { it.toList() }
        for (child in children) {
            restore(child, target.resolve(child.fileName.toString()))
        }
        if (source.newDirectoryStream().use { it.toList() }.isEmpty()) {
            source.delete()
        }
    }

    override fun onFinished() {
        TrashJobCompletions.onFinished()
    }

    companion object {
        private const val TAG = "RestoreFromTrashJob"
    }
}

/** Deletes entries of the trash of [storageRoot] for good, or empties it when [containers] is null. */
class DeleteFromTrashJob(
    private val storageRoot: Path,
    private val containers: List<Path>?
) : FileJob() {
    @Throws(IOException::class)
    override fun run() {
        val store = TrashStore(storageRoot)
        val entries = store.list().filter { containers == null || it.container in containers }
        for (entry in entries) {
            try {
                // The same delete as elsewhere: it can be cancelled and asks on errors. Only the
                // item is deleted this way, so that a skipped file leaves the metadata in place
                // and the entry stays listed with its original location.
                deleteRecursivelyWithPrompts(entry.item)
                if (!entry.item.exists(LinkOption.NOFOLLOW_LINKS)) {
                    // Nothing of the item is left: the metadata and the folders go without asking.
                    store.removeRestoredContainer(entry)
                }
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                e.logFailure(TAG, "Cannot delete from the trash")
                showToast(
                    getString(R.string.trash_delete_error_format, entry.name, e.toUserMessage())
                )
            }
        }
    }

    override fun onFinished() {
        TrashJobCompletions.onFinished()
    }

    companion object {
        private const val TAG = "DeleteFromTrashJob"
    }
}

/** Whether restoring [sourceIsDirectory] over [targetIsDirectory] would replace a file by a folder or back. */
internal fun isRestoreTypeConflict(sourceIsDirectory: Boolean, targetIsDirectory: Boolean): Boolean =
    sourceIsDirectory != targetIsDirectory
