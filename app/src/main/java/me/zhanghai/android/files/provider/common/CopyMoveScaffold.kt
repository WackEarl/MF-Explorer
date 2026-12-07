/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.NoSuchFileException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/*
 * The control flow that every remote provider's copy and move shares. A provider only supplies the
 * primitives (open, rename, delete, ...) and translates its own errors into IOExceptions.
 */

/**
 * Applies the rules for an already existing target: the same file is a no-op that only reports
 * progress, and any other existing target needs [CopyOptions.replaceExisting].
 *
 * @param sameFile whether [source] and [target] are the same file, which is only asked about when
 * the target exists; providers that can identify files better than by path override it
 * @return whether [source] and [target] are the same existing file, so that nothing is left to do
 * @throws FileAlreadyExistsException if the target exists and must not be replaced
 */
@Throws(IOException::class)
internal fun <P : Any> checkExistingTarget(
    source: P,
    target: P,
    targetExists: Boolean,
    sourceSize: Long,
    copyOptions: CopyOptions,
    sameFile: () -> Boolean = { source == target }
): Boolean {
    if (!targetExists) {
        return false
    }
    if (sameFile()) {
        copyOptions.progressListener?.invoke(sourceSize)
        return true
    }
    if (!copyOptions.replaceExisting) {
        throw FileAlreadyExistsException(source.toString(), target.toString(), null)
    }
    return false
}

/** The name of the temporary sibling that a copy writes to while the old target stays in place. */
internal fun tempCopyFileName(fileName: ByteString?): ByteString =
    ".${fileName?.toString().orEmpty()}.mftmp${System.nanoTime()}".toByteString()

/** The provider specific steps of [copyStreams]. Every failure must be an [IOException]. */
internal interface StreamCopy {
    fun openSource(): InputStream

    fun openTarget(): OutputStream

    /** Puts what was written in its final place. A no-op when the target was written directly. */
    fun commit()

    /** Best-effort removal of what was written, called when the copy or the commit failed. */
    fun discard()

    fun sourceCloseFailed(e: IOException): IOException = e

    fun targetCloseFailed(e: IOException): IOException = e
}

/**
 * Copies the bytes from [StreamCopy.openSource] to [StreamCopy.openTarget] and commits them.
 *
 * A failed or interrupted copy discards the partial target and rethrows the original exception; a
 * failure to close a stream during that cleanup is only added to it as suppressed. When the copy
 * succeeded and is committed, a failure to close is reported but nothing is discarded.
 */
@Throws(IOException::class)
internal fun copyStreams(copy: StreamCopy, copyOptions: CopyOptions) {
    val inputStream = copy.openSource()
    try {
        copyToTarget(copy, inputStream, copyOptions)
    } catch (t: Throwable) {
        try {
            inputStream.close()
        } catch (e: IOException) {
            t.addSuppressed(e)
        }
        throw t
    }
    try {
        inputStream.close()
    } catch (e: IOException) {
        throw copy.sourceCloseFailed(e)
    }
}

private fun copyToTarget(copy: StreamCopy, inputStream: InputStream, copyOptions: CopyOptions) {
    val outputStream = copy.openTarget()
    try {
        inputStream.copyTo(
            outputStream, copyOptions.progressIntervalMillis, copyOptions.progressListener
        )
        copy.commit()
    } catch (t: Throwable) {
        try {
            outputStream.close()
        } catch (e: IOException) {
            t.addSuppressed(e)
        }
        copy.discard()
        throw t
    }
    try {
        outputStream.close()
    } catch (e: IOException) {
        throw copy.targetCloseFailed(e)
    }
}

/**
 * The provider specific steps of [moveByRenameOrCopy]. Every failure must be an [IOException],
 * except that [deleteSource] and [deleteTarget] may also throw an [UnsupportedOperationException]
 * for a provider that cannot delete.
 */
internal interface Move {
    /**
     * Tries the provider's rename, which is much cheaper than copying.
     *
     * @return whether the rename succeeded. When [CopyOptions.atomicMove] is set a failure must be
     * thrown instead of returned.
     */
    fun rename(): Boolean

    /** Copies with [copyOptions], which is the fallback when [rename] did not work. */
    fun copy(copyOptions: CopyOptions)

    fun deleteSource()

    /** Called to roll back the copy when [deleteSource] failed. */
    fun deleteTarget()
}

/**
 * Moves by [Move.rename], or else by copying and then deleting the source.
 *
 * If the source cannot be deleted the copy is rolled back and the failure is thrown. A source that
 * is already gone after the copy counts as moved, and the copy is kept.
 *
 * @param fallbackReplaceExisting whether the fallback copy may replace the target
 */
@Throws(IOException::class)
internal fun moveByRenameOrCopy(
    move: Move,
    copyOptions: CopyOptions,
    sourceSize: Long,
    fallbackReplaceExisting: Boolean = copyOptions.replaceExisting
) {
    if (move.rename()) {
        copyOptions.progressListener?.invoke(sourceSize)
        return
    }
    check(!copyOptions.atomicMove) { "An atomic move must not fall back to copying" }
    move.copy(
        CopyOptions(
            fallbackReplaceExisting, true, false, true, copyOptions.progressIntervalMillis,
            copyOptions.progressListener
        )
    )
    try {
        move.deleteSource()
    } catch (e: NoSuchFileException) {
        return
    } catch (e: IOException) {
        throw rollBackCopy(move, e)
    } catch (e: UnsupportedOperationException) {
        throw rollBackCopy(move, e)
    }
}

/** Deletes the copy of a move whose source could not be deleted, and returns [failure]. */
private fun <E : Exception> rollBackCopy(move: Move, failure: E): E {
    try {
        move.deleteTarget()
    } catch (e: IOException) {
        failure.addSuppressed(e)
    } catch (e: UnsupportedOperationException) {
        failure.addSuppressed(e)
    }
    return failure
}
