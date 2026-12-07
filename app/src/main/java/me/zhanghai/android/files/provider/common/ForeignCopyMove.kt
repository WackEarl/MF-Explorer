/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.AtomicMoveNotSupportedException
import java8.nio.file.CopyOption
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.LinkOption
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
import me.zhanghai.android.files.util.logFailure

internal object ForeignCopyMove {
    @Throws(IOException::class)
    fun copy(source: Path, target: Path, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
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
        // Paths of two providers are never the same file. An existing target only matters without
        // replaceExisting, otherwise it is deleted below.
        val targetMustNotExist = !copyOptions.replaceExisting
        checkExistingTarget(
            source, target, targetMustNotExist && target.exists(LinkOption.NOFOLLOW_LINKS),
            sourceAttributes.size(), copyOptions
        ) { false }
        when {
            sourceAttributes.isRegularFile -> {
                if (copyOptions.replaceExisting) {
                    target.deleteIfExists()
                }
                val openOptions = if (copyOptions.noFollowLinks) {
                    arrayOf(LinkOption.NOFOLLOW_LINKS)
                } else {
                    emptyArray()
                }
                copyStreams(ForeignStreamCopy(source, target, openOptions), copyOptions)
            }
            sourceAttributes.isDirectory -> {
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
        private val target: Path,
        private val openOptions: Array<out OpenOption>
    ) : StreamCopy {
        override fun openSource(): InputStream = source.newInputStream(*openOptions)

        override fun openTarget(): OutputStream =
            target.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)

        // Written directly to the target.
        override fun commit() {}

        override fun discard() {
            try {
                target.deleteIfExists()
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
            ForeignCopyMove.copy(source, target, *copyOptions.toArray())
        }

        override fun deleteSource() {
            source.delete()
        }

        override fun deleteTarget() {
            target.delete()
        }
    }
}

private const val FAILURE_LOG_TAG = "ForeignCopyMove"
