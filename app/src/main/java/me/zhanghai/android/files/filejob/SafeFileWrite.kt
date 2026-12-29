/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.UserActionRequiredException
import me.zhanghai.android.files.provider.common.createFile
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.setMode
import me.zhanghai.android.files.provider.common.tempCopyFileName
import me.zhanghai.android.files.provider.content.isContentPath
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.util.logFailure
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream

/**
 * Replaces the content of [target] with what [writeContent] writes. Where possible, the content goes
 * to a temporary sibling first that is then renamed over [target], so that a write that fails or is
 * interrupted leaves the old file whole. [target] is written directly only when that is not
 * possible: it is not a plain file, the sibling cannot be set up, or it cannot be renamed.
 */
@Throws(IOException::class)
internal fun writeFileSafely(target: Path, writeContent: (OutputStream) -> Unit) {
    val sibling = openSibling(target)
    if (sibling != null && replaceBySibling(target, sibling, writeContent)) {
        return
    }
    target.newOutputStream().use(writeContent)
}

private class Sibling(val path: Path, val outputStream: OutputStream)

/** Returns null when [target] has to be written directly. */
private fun openSibling(target: Path): Sibling? {
    val attributes = readPlainFileAttributes(target)
    val targetPath = (target as? ByteStringListPath<*>)?.takeIf { it.parent != null }
    if (attributes == null || targetPath == null) {
        return null
    }
    val path = targetPath.resolveSibling(tempCopyFileName(targetPath.fileNameByteString))
    var sibling: Sibling? = null
    var isForeign = false
    try {
        sibling = createSibling(path, attributes)
    } catch (e: FileAlreadyExistsException) {
        // Not ours, so it must not be deleted.
        isForeign = true
        e.logFailure(FAILURE_LOG_TAG, "The temporary file exists")
    } catch (e: IOException) {
        e.rethrowIfNoFallback()
        e.logFailure(FAILURE_LOG_TAG, "Cannot create a temporary file")
    } catch (e: UnsupportedOperationException) {
        e.logFailure(FAILURE_LOG_TAG, "Cannot create a temporary file")
    } finally {
        if (sibling == null && !isForeign) {
            discard(path)
        }
    }
    return sibling
}

/** Returns null when [target] is not a plain file that a sibling could replace. */
private fun readPlainFileAttributes(target: Path): BasicFileAttributes? =
    if (target.isDocumentPath || target.isContentPath || target.isArchivePath) {
        null
    } else {
        try {
            readAttributes(target).takeIf { it.isRegularFile }
        } catch (e: NoSuchFileException) {
            // A new file is the ordinary case here.
            e.rethrowIfNoFallback()
            null
        } catch (e: IOException) {
            e.rethrowIfNoFallback()
            e.logFailure(FAILURE_LOG_TAG, "Cannot read the attributes")
            null
        } catch (e: UnsupportedOperationException) {
            e.logFailure(FAILURE_LOG_TAG, "Cannot read the attributes")
            null
        }
    }

private fun readAttributes(path: Path): BasicFileAttributes =
    Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)

/** Returns null when the sibling cannot get the owner and permissions of the target. */
private fun createSibling(path: Path, targetAttributes: BasicFileAttributes): Sibling? {
    val outputStream = if (targetAttributes !is PosixFileAttributes) {
        path.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    } else if (createWithAccessOf(path, targetAttributes)) {
        path.newOutputStream(StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
    } else {
        null
    }
    return outputStream?.let { Sibling(path, it) }
}

/**
 * Creates an empty file at [path] with the permissions of the target, which are thus in place before
 * there is any content to protect. Returns whether owner, group, mode and SELinux context match.
 */
private fun createWithAccessOf(path: Path, target: PosixFileAttributes): Boolean {
    path.createFile()
    var attributes = readAttributes(path) as? PosixFileAttributes
    val mode = target.mode()
    if (mode != null && mode != attributes?.mode()) {
        path.setMode(mode)
        attributes = readAttributes(path) as? PosixFileAttributes
    }
    return attributes != null && attributes.owner() == target.owner() &&
        attributes.group() == target.group() && attributes.mode() == target.mode() &&
        attributes.seLinuxContext() == target.seLinuxContext()
}

/** Returns false when only the rename failed, so that [target] may be written directly. */
private fun replaceBySibling(
    target: Path,
    sibling: Sibling,
    writeContent: (OutputStream) -> Unit
): Boolean {
    var isReplaced = false
    try {
        sibling.outputStream.use(writeContent)
        isReplaced = rename(sibling.path, target)
    } finally {
        if (!isReplaced) {
            discard(sibling.path)
        }
    }
    return isReplaced
}

private fun rename(source: Path, target: Path): Boolean =
    try {
        source.moveTo(
            target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE
        )
        true
    } catch (e: IOException) {
        e.rethrowIfNoFallback()
        e.logFailure(FAILURE_LOG_TAG, "Cannot rename the temporary file")
        false
    } catch (e: UnsupportedOperationException) {
        e.logFailure(FAILURE_LOG_TAG, "Cannot rename the temporary file")
        false
    }

/**
 * Throws when a failure must not lead to writing the target directly: the job was cancelled, which
 * some providers only tell through the interrupt status, or the user has to act first.
 */
private fun IOException.rethrowIfNoFallback() {
    if (this is InterruptedIOException || this is UserActionRequiredException) {
        throw this
    }
    if (Thread.currentThread().isInterrupted) {
        throw InterruptedIOException().also { it.initCause(this) }
    }
}

/** Deletes the temporary file if it is there. A failure never hides the one that led here. */
private fun discard(path: Path) {
    // A cancelled job must still be able to clean up.
    val isInterrupted = Thread.interrupted()
    try {
        path.delete(false)
    } catch (e: NoSuchFileException) {
        // Nothing was created.
        e.logFailure(FAILURE_LOG_TAG, "No temporary file to delete")
    } catch (e: IOException) {
        e.logFailure(FAILURE_LOG_TAG, "Cannot delete the temporary file")
    } catch (e: UnsupportedOperationException) {
        e.logFailure(FAILURE_LOG_TAG, "Cannot delete the temporary file")
    } finally {
        if (isInterrupted) {
            Thread.currentThread().interrupt()
        }
    }
}

private const val FAILURE_LOG_TAG = "SafeFileWrite"
