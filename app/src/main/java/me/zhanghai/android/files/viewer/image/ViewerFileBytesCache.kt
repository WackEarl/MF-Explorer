/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.file.lastModifiedInstant
import java.io.IOException

/**
 * The bytes of remote files the large image view has read, so a page that is bound again, e.g.
 * after RecyclerView recycled its holder, decodes its base layer and tiles without reading the
 * whole file from the share again. The large image view keeps no image of its own once it is
 * recycled, unlike Coil's memory cache for the normal view.
 *
 * An entry only counts for the same file size and modification time. Only files up to
 * [maxEntryBytes] are kept, at most [maxBytes] in total, the least recently used dropped first.
 */
internal class ViewerFileBytesCache(
    private val maxBytes: Long = defaultMaxBytes(),
    private val maxEntryBytes: Long = MAX_ENTRY_BYTES
) {
    private data class Key(val path: String, val size: Long, val lastModifiedMillis: Long)

    private val entries = LinkedHashMap<Key, ByteArray>(16, 0.75f, true)
    private var totalBytes = 0L

    /**
     * The cached bytes of [path] with [attributes], otherwise [read], which are then cached. With
     * no [attributes], nothing is cached. The bytes are shared, and must not be changed.
     */
    @Throws(IOException::class)
    fun getOrRead(path: Path, attributes: BasicFileAttributes?, read: () -> ByteArray): ByteArray {
        if (attributes == null) {
            return read()
        }
        val key = Key(
            path.toString(), attributes.size(), attributes.lastModifiedInstant.toEpochMilli()
        )
        synchronized(entries) { entries[key] }?.let { return it }
        val bytes = read()
        // A file that changed while it was read is not the file of these attributes.
        if (bytes.size.toLong() == attributes.size() && bytes.size <= maxEntryBytes &&
            bytes.size <= maxBytes) {
            synchronized(entries) {
                entries.remove(key)?.let { totalBytes -= it.size }
                entries[key] = bytes
                totalBytes += bytes.size
                val iterator = entries.values.iterator()
                while (totalBytes > maxBytes && iterator.hasNext()) {
                    totalBytes -= iterator.next().size
                    iterator.remove()
                }
            }
        }
        return bytes
    }

    companion object {
        /** A 12 MP JPEG is a few MiB. A 27 MB one is read again, as before. */
        private const val MAX_ENTRY_BYTES = 12L * 1024 * 1024

        private fun defaultMaxBytes(): Long =
            minOf(32L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8)

        val shared = ViewerFileBytesCache()
    }
}
