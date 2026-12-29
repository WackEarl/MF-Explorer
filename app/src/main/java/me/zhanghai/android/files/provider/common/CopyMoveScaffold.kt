/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.StandardCopyOption
import java8.nio.file.NoSuchFileException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import me.zhanghai.android.files.util.logFailure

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
/**
 * Rejects [StandardCopyOption.ATOMIC_MOVE] on copy operations.
 */
internal fun requireNotAtomicMove(copyOptions: CopyOptions) {
    if (copyOptions.atomicMove) {
        throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
    }
}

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

    /**
     * The size of what was written, read back after the target was closed, or null when the
     * provider cannot tell cheaply. A size other than the copied byte count discards the copy.
     */
    fun writtenSize(): Long? = null

    fun sourceCloseFailed(e: IOException): IOException = e

    fun targetCloseFailed(e: IOException): IOException = e
}

/**
 * Copies the bytes from [StreamCopy.openSource] to [StreamCopy.openTarget], closes the target and
 * only then commits it.
 *
 * The target is closed before the commit because a provider may buffer writes and send the last
 * of them only on close, e.g. NFS. A commit before that would put a file under its final name, and
 * on replace remove the original, before all of it was written. A failed or interrupted copy, a
 * target that cannot be closed, a target whose [StreamCopy.writtenSize] is short and a failed
 * commit all discard the partial target and rethrow; a
 * failure to close a stream during that cleanup is only added as suppressed.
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
    val outputStream = CountingOutputStream(copy.openTarget())
    try {
        inputStream.copyTo(
            outputStream, copyOptions.progressIntervalMillis, copyOptions.progressListener
        )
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
        // The last bytes may not have been written: the target is incomplete.
        copy.discard()
        throw copy.targetCloseFailed(e)
    }
    val writtenSize = try {
        copy.writtenSize()
    } catch (t: Throwable) {
        copy.discard()
        throw t
    }
    if (writtenSize != null && writtenSize != outputStream.count) {
        copy.discard()
        throw IOException("Incomplete copy: $writtenSize of ${outputStream.count} bytes written")
    }
    try {
        copy.commit()
    } catch (t: Throwable) {
        copy.discard()
        throw t
    }
}

private class CountingOutputStream(private val outputStream: OutputStream) : OutputStream() {
    var count = 0L
        private set

    override fun write(b: Int) {
        outputStream.write(b)
        ++count
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        outputStream.write(b, off, len)
        count += len
    }

    override fun flush() {
        outputStream.flush()
    }

    override fun close() {
        outputStream.close()
    }
}

/**
 * The provider specific steps of [moveByRenameOrCopy]. Every failure must be an [IOException],
 * except that [deleteSource], [sourceExists] and [deleteTarget] may also throw an
 * [UnsupportedOperationException] for a provider that cannot delete or look up.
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

    /**
     * Asks the provider again whether the source is still there, after [deleteSource] failed.
     * Must not follow links.
     *
     * @return false only if the provider says that the source was not found; every other failure
     * must be thrown.
     */
    fun sourceExists(): Boolean

    /** Called to roll back the copy when [deleteSource] failed and the source is still there. */
    fun deleteTarget()
}

/**
 * The options for a move, which for a directory is always atomic: copying a directory only creates
 * an empty one, and deleting the source then loses whatever the server deletes along with it.
 */
internal fun CopyOptions.forMoveOf(isDirectory: Boolean): CopyOptions =
    if (isDirectory) {
        CopyOptions(
            replaceExisting, copyAttributes, true, noFollowLinks, progressIntervalMillis,
            progressListener
        )
    } else {
        this
    }

/**
 * Moves by [Move.rename], or else by copying and then deleting the source.
 *
 * A source that is gone after the copy counts as moved and the copy is kept, also when deleting it
 * failed, e.g. because the server deleted it but its reply got lost. The copy is only rolled back,
 * and the failure thrown, when the source is known to be still there. If that cannot be found out,
 * the copy is kept and the failure thrown.
 *
 * A directory is never moved by copying, so providers pass the options of [forMoveOf].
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
        if (sourceExistsAfter(move, e)) {
            throw rollBackCopy(move, e)
        }
        e.logFailure(FAILURE_LOG_TAG, "The source is gone although deleting it failed")
    } catch (e: UnsupportedOperationException) {
        // Nothing was sent, so the source is still there.
        throw rollBackCopy(move, e)
    }
}

/** [Move.sourceExists], or else throws [failure] with the reason why it cannot be told. */
private fun sourceExistsAfter(move: Move, failure: IOException): Boolean =
    try {
        move.sourceExists()
    } catch (e: IOException) {
        failure.addSuppressed(e)
        throw failure
    } catch (e: UnsupportedOperationException) {
        failure.addSuppressed(e)
        throw failure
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

private const val FAILURE_LOG_TAG = "CopyMoveScaffold"
