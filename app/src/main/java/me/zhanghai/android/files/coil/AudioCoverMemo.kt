/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.file.lastModifiedInstant

/** Most bytes read from one remote audio file for its cover. A larger cover gets no thumbnail. */
internal const val AUDIO_THUMBNAIL_READ_BUDGET = 8L * 1024 * 1024

/**
 * Audio files known to have no embedded picture, in memory only.
 *
 * A missing picture is not cached anywhere else: the disk cache only stores thumbnails, so every
 * bind of such a file opened it again, over the network for a remote file. The key is the path,
 * modification time and size, so a changed file is read again.
 *
 * Only a stable result is stored: never after a cancellation or a read failure, and never for a
 * video. The caller decides; this class only keeps the keys.
 */
internal object AudioCoverMemo {
    private const val MAX_ENTRIES = 512
    private const val INITIAL_CAPACITY = 16
    private const val LOAD_FACTOR = 0.75f

    private val keys = object : LinkedHashMap<String, Unit>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
            size > MAX_ENTRIES
    }

    fun key(path: Path, attributes: BasicFileAttributes): String =
        "${attributes.lastModifiedInstant.toEpochMilli()}:${attributes.size()}:$path"

    fun hasNoPicture(key: String): Boolean = synchronized(keys) { keys[key] != null }

    fun rememberNoPicture(key: String) {
        synchronized(keys) { keys[key] = Unit }
    }

    fun clear() {
        synchronized(keys) { keys.clear() }
    }
}
