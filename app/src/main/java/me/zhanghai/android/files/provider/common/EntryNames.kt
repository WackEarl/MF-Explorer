/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.util.Log
import java.util.Collections
import java8.nio.file.Path

private const val TAG = "EntryNames"

private val INVALID_ENTRY_NAMES = setOf(ByteString.EMPTY, ".".toByteString(), "..".toByteString())

/**
 * Whether this can be the name of a single entry in a directory. Looks at the bytes only, so a name
 * that is not valid UTF-8 is fine. Use [ByteStringListPath.isValidEntryName] when the directory is
 * known.
 */
fun ByteString.isValidEntryName(): Boolean =
    this !in INVALID_ENTRY_NAMES && !contains('/'.code.toByte()) && !contains('\u0000'.code.toByte())

/**
 * The directories whose last listing left out an entry. Such a directory is not empty even when
 * everything that was listed is gone, so a move must not delete it.
 *
 * The paths are held strongly: an entry that disappeared during a move would lose the file.
 */
object OmittedEntries {
    private val directories = Collections.synchronizedSet(mutableSetOf<Path>())

    operator fun contains(directory: Path): Boolean = directory in directories

    /** Records the result of a listing of [directory]. */
    fun update(directory: Path, hasOmitted: Boolean) {
        if (hasOmitted) {
            directories.add(directory)
            Log.w(TAG, "Left out entries with an invalid name")
        } else {
            directories.remove(directory)
        }
    }
}

/**
 * The entries of a listing of [directory] that have a valid name. When the listing was read to the
 * end, or an entry was left out, [OmittedEntries] is updated.
 */
fun <T> Sequence<T>.withValidEntryNames(
    directory: ByteStringListPath<*>,
    name: (T) -> ByteString
): Sequence<T> = sequence {
    var hasOmitted = false
    for (entry in this@withValidEntryNames) {
        if (directory.isValidEntryName(name(entry))) {
            yield(entry)
        } else if (!hasOmitted) {
            hasOmitted = true
            OmittedEntries.update(directory, true)
        }
    }
    if (!hasOmitted) {
        OmittedEntries.update(directory, false)
    }
}
