/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.AtomicMoveNotSupportedException
import java8.nio.file.CopyOption
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import me.zhanghai.android.files.provider.document.isSameLocation
import me.zhanghai.android.files.util.logFailure

internal object ForeignCopyMove {
    @Throws(IOException::class)
    fun copy(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        requireNotAtomicMove(copyOptions)
        transfer(source, target, copyOptions, isMove = false)
    }

    /** [copy], or with [isMove] the copying half of a move, which refuses a directory. */
    @Throws(IOException::class)
    private fun transfer(source: Path, target: Path, copyOptions: CopyOptions, isMove: Boolean) {
        // Replacing would remove the source. Not returning, or a move would then delete it.
        if (copyOptions.replaceExisting && isSameLocation(source, target)) {
            throw FileSystemException(
                source.toString(), target.toString(), "Source and target are the same file"
            )
        }
        val linkOptions = if (copyOptions.noFollowLinks) {
            arrayOf(LinkOption.NOFOLLOW_LINKS)
        } else {
            emptyArray()
        }
        val sourceAttributes = source.readAttributes(BasicFileAttributes::class.java, *linkOptions)
        if (!(sourceAttributes.isRegularFile || sourceAttributes.isDirectory
                || sourceAttributes.isSymbolicLink)) {
            throw IOException("Cannot copy special file to foreign provider")
        }
        // A local path and a document can be the same file, but only replacing it loses data.
        val targetExists = target.exists(LinkOption.NOFOLLOW_LINKS)
        checkExistingTarget(
            source, target, targetExists, sourceAttributes.size(), copyOptions
        ) { false }
        when {
            sourceAttributes.isRegularFile -> {
                // Write beside an existing file and rename over it once everything is written,
                // as #136 does for the remote providers. Deleting first loses the old file when
                // the copy fails.
                val writePath = if (targetExists) target.tempCopy() else target
                val openOptions = if (copyOptions.noFollowLinks) {
                    arrayOf(LinkOption.NOFOLLOW_LINKS)
                } else {
                    emptyArray()
                }
                copyStreams(
                    ForeignStreamCopy(source, writePath, target, openOptions),
                    copyOptions
                )
            }
            sourceAttributes.isDirectory -> {
                // Only an empty directory would be created, and deleting the source may be
                // recursive.
                if (isMove) {
                    throw FileSystemException(
                        source.toString(), target.toString(),
                        "Cannot move a directory to a foreign provider"
                    )
                }
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                target.createDirectory()
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            sourceAttributes.isSymbolicLink -> {
                val sourceTarget = source.readSymbolicLink()
                try {
                    // Might throw UnsupportedOperationException, so we cannot delete beforehand.
                    target.createSymbolicLink(sourceTarget)
                } catch (e: FileAlreadyExistsException) {
                    if (!copyOptions.replaceExisting) {
                        throw e
                    }
                    target.deleteIfExists()
                    target.createSymbolicLink(sourceTarget)
                }
                copyOptions.progressListener?.invoke(sourceAttributes.size())
            }
            else -> throw AssertionError()
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from
        // now on.
        val targetAttributeView = target.getFileAttributeView(BasicFileAttributeView::class.java)!!
        val lastModifiedTime = sourceAttributes.lastModifiedTime()
            .takeIf { it != FileTime::class.EPOCH }
        val lastAccessTime = if (copyOptions.copyAttributes) {
            sourceAttributes.lastAccessTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        val creationTime = if (copyOptions.copyAttributes) {
            sourceAttributes.creationTime().takeIf { it != FileTime::class.EPOCH }
        } else {
            null
        }
        try {
            targetAttributeView.setTimes(lastModifiedTime, lastAccessTime, creationTime)
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
        } catch (e: UnsupportedOperationException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
        }
    }

    @Throws(IOException::class)
    fun move(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw AtomicMoveNotSupportedException(
                source.toString(), target.toString(),
                "Cannot move file atomically to foreign provider"
            )
        }
        // A move between providers is never a rename, so the size for a rename is not needed.
        moveByRenameOrCopy(ForeignMove(source, target), copyOptions, sourceSize = 0)
    }

    private class ForeignStreamCopy(
        private val source: Path,
        private val writePath: Path,
        private val target: Path,
        private val openOptions: Array<out OpenOption>
    ) : StreamCopy {
        private val viaTempFile = writePath != target

        override fun openSource(): InputStream = source.newInputStream(*openOptions)

        override fun openTarget(): OutputStream =
            writePath.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)

        override fun commit() {
            if (!viaTempFile) {
                return
            }
            try {
                // Replaces an existing target in one step on most providers.
                writePath.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (e: FileAlreadyExistsException) {
                // The provider's own move does not replace an existing target.
            }
            // Back the old target up next to it, put the copy in its place, and restore the backup
            // if that fails, so the original target is never lost.
            val backup = target.tempCopy()
            target.moveTo(backup)
            try {
                writePath.moveTo(target)
            } catch (e: IOException) {
                restoreBackup(backup, e)
                throw e
            }
            try {
                backup.deleteIfExists()
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Cannot remove the backup of the old target")
            } catch (e: UnsupportedOperationException) {
                e.logFailure(FAILURE_LOG_TAG, "Cannot remove the backup of the old target")
            }
        }

        private fun restoreBackup(backup: Path, failure: Exception) {
            try {
                backup.moveTo(target)
            } catch (e: IOException) {
                failure.addSuppressed(e)
            } catch (e: UnsupportedOperationException) {
                failure.addSuppressed(e)
            }
        }

        override fun discard() {
            try {
                writePath.deleteIfExists()
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Cannot remove the partial copy")
            } catch (e: UnsupportedOperationException) {
                e.logFailure(FAILURE_LOG_TAG, "Cannot remove the partial copy")
            }
        }
    }

    private class ForeignMove(private val source: Path, private val target: Path) : Move {
        override fun rename(): Boolean = false

        override fun copy(copyOptions: CopyOptions) {
            transfer(source, target, copyOptions, isMove = true)
        }

        override fun deleteSource() {
            source.delete()
        }

        // Not exists(), which also returns false when the lookup fails.
        override fun sourceExists(): Boolean =
            try {
                source.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                true
            } catch (expected: NoSuchFileException) {
                false
            }

        override fun deleteTarget() {
            target.delete()
        }
    }
}

private const val FAILURE_LOG_TAG = "ForeignCopyMove"

/**
 * A hidden temporary file next to this path, named like the temporary files of the copy/move
 * scaffold ([tempCopyFileName]).
 */
private fun Path.tempCopy(): Path {
    val path = this as? ByteStringListPath<*> ?: throw IOException(
        "Cannot create a temporary copy next to a path of this type"
    )
    return path.resolveSibling(tempCopyFileName(path.fileNameByteString))
}
