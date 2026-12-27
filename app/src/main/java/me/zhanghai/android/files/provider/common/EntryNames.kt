/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path

/** Whether this can be the name of a single entry in a directory. */
fun ByteString.isValidEntryName(): Boolean = true

/** The directories whose last listing left out an entry. */
object OmittedEntries {
    operator fun contains(directory: Path): Boolean = false

    fun update(directory: Path, hasOmitted: Boolean) {}
}

/** The entries of a complete listing of [directory] that have a valid name. */
fun <T> Sequence<T>.withValidEntryNames(
    directory: ByteStringListPath<*>,
    name: (T) -> ByteString
): Sequence<T> = this
