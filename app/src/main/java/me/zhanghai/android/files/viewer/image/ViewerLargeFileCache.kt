/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.file.lastModifiedInstant
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.provider.nfs.newViewerByteChannel
import me.zhanghai.android.files.provider.nfs.newViewerInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * The bytes of large remote images on disk, for files too large for [ViewerFileBytesCache].
 *
 * Every byte read from the share is also appended to a file in the app's cache. A read that is
 * cancelled, e.g. because the user swiped on, leaves the bytes it got there, and the next read of
 * the page continues at that offset instead of at byte 0. A file read to its end is kept, so the
 * page decodes from local storage when the user comes back to it.
 *
 * An entry counts only for the same path, file size and modification time; its file name is a
 * hash of these, never the path itself. At most [maxBytes] are kept, the least recently used
 * dropped first. Off, like the thumbnail disk cache, when [isEnabled] says so.
 *
 * Only one read of a file uses its entry at a time. Another one waits for it for a moment, and
 * reads the file as before if it is still busy then. The bytes are read into one array of the file's size, which the caller gets.
 */
internal class ViewerLargeFileCache(
    private val directory: () -> File = { File(application.cacheDir, DIRECTORY) },
    private val maxBytes: Long = MAX_BYTES,
    private val minFileBytes: Long = MIN_FILE_BYTES,
    private val isEnabled: () -> Boolean = { Settings.CACHE_REMOTE_FILES_ON_DISK.valueCompat },
    /** Free space that must be left on the cache's volume after a file was written. */
    private val reserveBytes: Long = RESERVE_BYTES,
    /** How long a read waits for another read of the same file, e.g. a cancelled one. */
    private val busyWaitMillis: Long = BUSY_WAIT_MILLIS
) {
    /**
     * One permit per entry. A read that was just cancelled can still be ending on its thread
     * when the page loads again, so the new read waits for it. Both take the permit before their
     * viewer turn, so they cannot wait for each other the other way round.
     */
    private val permits = ConcurrentHashMap<String, Semaphore>()
    private val trimLock = Any()

    /**
     * The bytes of [path], from this cache as far as it has them and from [open] at the offset
     * after them. Returns null if this cache does not take the file, e.g. because it is small,
     * has no [attributes] or is still read by another load: the caller then reads it itself.
     * Also null if the file turned out to have another size than [attributes] say.
     */
    @Throws(IOException::class)
    fun readOrNull(
        path: Path,
        attributes: BasicFileAttributes?,
        timing: ViewerLoadTiming? = null,
        open: (offset: Long) -> InputStream
    ): ByteArray? {
        attributes ?: return null
        val size = attributes.size()
        if (size < minFileBytes || size > maxBytes || size > MAX_ARRAY_SIZE || !isEnabled()) {
            return null
        }
        val key = key(path.toString(), size, attributes.lastModifiedInstant.toEpochMilli())
        val permit = permits.computeIfAbsent(key) { Semaphore(1) }
        if (!permit.tryAcquire(busyWaitMillis, TimeUnit.MILLISECONDS)) {
            return null
        }
        try {
            return read(key, size.toInt(), timing, open)
        } finally {
            permit.release()
        }
    }

    private fun read(
        key: String,
        size: Int,
        timing: ViewerLoadTiming?,
        open: (offset: Long) -> InputStream
    ): ByteArray? {
        val directory = directory()
        if (!directory.isDirectory && !directory.mkdirs()) {
            return null
        }
        val complete = File(directory, key)
        val partial = File(directory, key + PARTIAL_SUFFIX)
        if (complete.length() == size.toLong()) {
            val bytes = ByteArray(size)
            if (readFully(complete, bytes, size) == size) {
                complete.setLastModified(System.currentTimeMillis())
                timing?.addCachedBytes(size.toLong())
                return bytes
            }
            complete.delete()
        }
        if (partial.length() > size) {
            partial.delete()
        }
        var offset = partial.length().toInt()
        if (directory.usableSpace - (size - offset) < reserveBytes) {
            return null
        }
        val bytes = ByteArray(size)
        if (offset > 0 && readFully(partial, bytes, offset) != offset) {
            partial.delete()
            offset = 0
        }
        timing?.addCachedBytes(offset.toLong())
        var position = offset
        var sameFile = true
        try {
            FileOutputStream(partial, offset > 0).use { output ->
                open(offset.toLong()).use { input ->
                    while (position < size) {
                        val count = input.read(bytes, position, minOf(CHUNK_BYTES, size - position))
                        if (count < 0) {
                            break
                        }
                        // Written right away: a cancel after this read keeps these bytes.
                        output.write(bytes, position, count)
                        position += count
                    }
                    sameFile = position == size && input.read() < 0
                }
            }
        } finally {
            trim(except = key)
        }
        if (!sameFile) {
            // Not the file of these attributes anymore: neither these bytes nor the entry count.
            partial.delete()
            return null
        }
        if (!partial.renameTo(complete)) {
            partial.delete()
        } else {
            complete.setLastModified(System.currentTimeMillis())
        }
        trim(except = key)
        return bytes
    }

    /** Drops the least recently used entries until at most [maxBytes] are kept. */
    private fun trim(except: String) {
        synchronized(trimLock) {
            val files = directory().listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            for (file in files.sortedBy { it.lastModified() }) {
                if (total <= maxBytes) {
                    break
                }
                val fileKey = file.name.removeSuffix(PARTIAL_SUFFIX)
                if (fileKey == except || isBusy(fileKey)) {
                    continue
                }
                val length = file.length()
                if (file.delete()) {
                    total -= length
                }
            }
        }
    }

    /** Deletes all entries that no load uses right now, e.g. when the setting is turned off. */
    fun clear() {
        synchronized(trimLock) {
            directory().listFiles()?.forEach { file ->
                if (!isBusy(file.name.removeSuffix(PARTIAL_SUFFIX))) {
                    file.delete()
                }
            }
        }
    }

    private fun isBusy(key: String): Boolean = permits[key]?.availablePermits() == 0

    private fun readFully(file: File, bytes: ByteArray, length: Int): Int =
        FileInputStream(file).use { input ->
            var position = 0
            while (position < length) {
                val count = input.read(bytes, position, length - position)
                if (count < 0) {
                    break
                }
                position += count
            }
            position
        }

    companion object {
        private const val DIRECTORY = "viewer_large_files"
        private const val PARTIAL_SUFFIX = ".part"

        /** Smaller files are kept in memory by [ViewerFileBytesCache]. */
        private const val MIN_FILE_BYTES = 12L * 1024 * 1024 + 1
        private const val MAX_BYTES = 256L * 1024 * 1024
        private const val RESERVE_BYTES = 64L * 1024 * 1024
        private const val CHUNK_BYTES = 256 * 1024
        private const val BUSY_WAIT_MILLIS = 3_000L

        internal fun key(path: String, size: Long, lastModifiedMillis: Long): String =
            MessageDigest.getInstance("SHA-256")
                .digest("$path\u0000$size\u0000$lastModifiedMillis".toByteArray())
                .joinToString("") { "%02x".format(it) }

        val shared = ViewerLargeFileCache()
    }
}

/** The largest array the VM is sure to allocate. */
private const val MAX_ARRAY_SIZE = Int.MAX_VALUE - 8L

/** A file that would take too much of the heap to be read whole. Names no path, it is logged. */
internal class ImageTooLargeException(size: Long, limit: Long) : IOException(
    "The image file ($size bytes) is too large for the memory available ($limit bytes)"
)

/**
 * The largest file the viewer reads into memory. Half of the heap is an estimate, not a measured
 * limit: the rest is left for what else the app holds.
 */
internal fun maxViewerFileBytes(maxMemory: Long = Runtime.getRuntime().maxMemory()): Long =
    maxMemory / 2

/**
 * Reads [path] for a decoder of the viewer: through [ViewerLargeFileCache] if it takes the file,
 * otherwise whole from [open].
 *
 * The size is that of [attributes], or [knownSizeBytes] for a file that is not cached. File
 * systems report 0 if they do not know it, and such a file is read to its end. So is a file that
 * turns out to have another size.
 *
 * @throws ImageTooLargeException if the file is known to be larger than [maxBytes], and then it is
 * not opened, or if it turns out to be larger than both its known size and [maxBytes].
 */
@Suppress("LongParameterList")
@Throws(IOException::class)
internal fun readViewerFile(
    path: Path,
    attributes: BasicFileAttributes?,
    largeFiles: ViewerLargeFileCache?,
    timing: ViewerLoadTiming?,
    knownSizeBytes: Long?,
    maxBytes: Long,
    open: (offset: Long) -> InputStream
): ByteArray {
    val size = (attributes?.size() ?: knownSizeBytes)?.takeIf { it > 0 }
    val limit = minOf(maxBytes, MAX_ARRAY_SIZE)
    if (size != null && size > limit) {
        throw ImageTooLargeException(size, limit)
    }
    return largeFiles?.readOrNull(path, attributes, timing, open) ?: open(0).use {
        if (size != null) it.readBytesWithSizeHint(size.toInt(), limit) else it.readBytes()
    }
}

/**
 * Opens [this] at [offset]. Seeks if the file system can, e.g. NFS, otherwise skips the bytes
 * before [offset].
 */
@Throws(IOException::class)
internal fun Path.newInputStreamAt(offset: Long): InputStream {
    if (offset == 0L) {
        return newViewerInputStream()
    }
    val channel = try {
        newViewerByteChannel()
    } catch (e: IOException) {
        return newViewerInputStream().also { it.skipFully(offset) }
    }
    var successful = false
    try {
        try {
            channel.position(offset)
        } catch (e: UnsupportedOperationException) {
            channel.close()
            return newViewerInputStream().also { it.skipFully(offset) }
        }
        val inputStream = java.nio.channels.Channels.newInputStream(channel)
        successful = true
        return inputStream
    } finally {
        if (!successful && channel.isOpen) {
            channel.close()
        }
    }
}

/**
 * Reads this stream to its end. A stream of [sizeHint] bytes is read into one array of that size,
 * unlike with [readBytes], which grows its buffer and needs a multiple of the size for a moment.
 * The hint may be wrong, e.g. for a content URI, whose size is what another app says.
 *
 * @throws ImageTooLargeException if the stream is longer than [sizeHint] and than [maxBytes].
 */
@Throws(IOException::class)
private fun InputStream.readBytesWithSizeHint(sizeHint: Int, maxBytes: Long): ByteArray {
    val bytes = ByteArray(sizeHint)
    var position = 0
    var count = 0
    while (position < sizeHint && count >= 0) {
        count = read(bytes, position, sizeHint - position)
        position += maxOf(count, 0)
    }
    if (position < sizeHint) {
        return bytes.copyOf(position)
    }
    val next = read()
    return if (next < 0) bytes else bytes + readRest(next, sizeHint, maxBytes)
}

/** The bytes from [first] to the end of this stream, of which [offset] bytes were read before. */
@Throws(IOException::class)
private fun InputStream.readRest(first: Int, offset: Int, maxBytes: Long): ByteArray {
    val rest = ByteArrayOutputStream()
    rest.write(first)
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var count = 0
    while (count >= 0) {
        rest.write(buffer, 0, count)
        val size = offset.toLong() + rest.size()
        if (size > maxBytes) {
            throw ImageTooLargeException(size, maxBytes)
        }
        count = read(buffer)
    }
    return rest.toByteArray()
}

/** Skips exactly [count] bytes, or throws at the end of the stream. */
@Throws(IOException::class)
internal fun InputStream.skipFully(count: Long) {
    var remaining = count
    while (remaining > 0) {
        val skipped = skip(remaining)
        if (skipped > 0) {
            remaining -= skipped
        } else if (read() >= 0) {
            remaining--
        } else {
            throw EOFException("$remaining bytes left to skip")
        }
    }
}
