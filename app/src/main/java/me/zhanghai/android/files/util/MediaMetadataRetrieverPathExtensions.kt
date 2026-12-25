/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import java.io.IOException
import java.nio.ByteBuffer
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.OpenOption
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.linux.isLinuxPath

val Path.isMediaMetadataRetrieverCompatible: Boolean
    get() = !isFtpPath

/**
 * [options], [readBudget] and [isCancelled] only apply to a path read through a byte channel (a
 * Linux or document path is read by the platform, not over the network). Once [isCancelled]
 * returns true, every read fails at once, so the retriever stops instead of reading a file nobody
 * waits for any more. After [readBudget] bytes every read fails the same way and
 * [onReadBudgetReached] is called once.
 */
fun MediaMetadataRetriever.setDataSource(
    path: Path,
    vararg options: OpenOption,
    readBudget: Long = Long.MAX_VALUE,
    onReadBudgetReached: () -> Unit = {},
    isCancelled: () -> Boolean = { false }
) {
    when {
        path.isLinuxPath -> setDataSource(path.toFile().path)
        path.isDocumentPath ->
            DocumentResolver.openParcelFileDescriptor(path as DocumentResolver.Path, "r")
                .use { pfd -> setDataSource(pfd.fileDescriptor) }
        else -> {
            val channel = try {
                path.newByteChannel(*options)
            } catch (e: IOException) {
                throw IllegalArgumentException(e)
            }
            setDataSource(PathMediaDataSource(channel, isCancelled, readBudget, onReadBudgetReached))
        }
    }
}

internal class PathMediaDataSource(
    private val channel: SeekableByteChannel,
    private val isCancelled: () -> Boolean,
    private val readBudget: Long = Long.MAX_VALUE,
    private val onReadBudgetReached: () -> Unit = {}
) : MediaDataSource() {
    @Volatile
    private var isClosed = false

    // The media server reads one request at a time but on whichever binder thread is free, so
    // the counters must be visible across threads. Reads are not concurrent: no atomic update.
    @Volatile
    private var bytesRead = 0L

    @Volatile
    private var isBudgetReported = false

    @Throws(IOException::class)
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        val remaining = readBudget - bytesRead
        return when {
            // The media server may still read after release() or a cancelled request. -1 ends
            // that read without another round trip.
            isClosed || isCancelled() -> -1
            remaining <= 0L -> {
                if (!isBudgetReported) {
                    isBudgetReported = true
                    onReadBudgetReached()
                }
                -1
            }
            else -> readWithin(position, buffer, offset, minOf(size.toLong(), remaining).toInt())
        }
    }

    private fun readWithin(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        channel.position(position)
        val count = channel.read(ByteBuffer.wrap(buffer, offset, size))
        if (count > 0) {
            bytesRead += count
        }
        return count
    }

    @Throws(IOException::class)
    override fun getSize(): Long {
        return channel.size()
    }

    @Throws(IOException::class)
    override fun close() {
        isClosed = true
        channel.close()
    }
}
