/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.AccessDeniedException
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import me.zhanghai.android.files.provider.nfs.newViewerByteChannel

/**
 * Reads the bytes of one file of this app straight from its [Path], on whatever file system the
 * path belongs to: local, SFTP, SMB, NFS, WebDAV, FTP, an archive and so on.
 *
 * Everything outside of this app reads through a `content:` URI of the file provider, which hands
 * out a file descriptor that the file provider backs with a proxy for non local file systems.
 * The player of this app runs in the same process, so it can skip the provider and the proxy
 * file descriptor: no binder call and no copy per read, and a failure of the file system reaches
 * the player as the exception it is, which the error text of the player depends on.
 *
 * Playback needs a seekable channel, and every file system of the app provides one.
 */
@OptIn(UnstableApi::class)
class PathDataSource(
    private val openChannel: () -> SeekableByteChannel
) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var channel: SeekableByteChannel? = null
    private var bytesRemaining = 0L
    private var opened = false

    // Read ahead, so that the many small reads of the extractors do not each become a request to
    // the file system, which for a network storage means a round trip.
    private val readAhead: ByteBuffer = ByteBuffer.allocate(READ_AHEAD_SIZE)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        try {
            val channel = openChannel()
            this.channel = channel
            val size = channel.size()
            if (dataSpec.position > size) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            channel.position(dataSpec.position)
            readAhead.clear().limit(0)
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                size - dataSpec.position
            }
            if (bytesRemaining < 0) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
        } catch (e: DataSourceException) {
            // Is an IOException too, but has its error code already.
            closeQuietly()
            throw e
        } catch (e: IOException) {
            closeQuietly()
            throw toDataSourceException(e)
        } catch (e: RuntimeException) {
            closeQuietly()
            throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) {
            return 0
        }
        if (bytesRemaining == 0L) {
            return C.RESULT_END_OF_INPUT
        }
        val channel = channel ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        if (!readAhead.hasRemaining()) {
            readAhead.clear()
            readAhead.limit(minOf(bytesRemaining, readAhead.capacity().toLong()).toInt())
            val filled = try {
                channel.read(readAhead)
            } catch (e: IOException) {
                readAhead.clear().limit(0)
                throw toDataSourceException(e)
            }
            if (filled == -1) {
                readAhead.clear().limit(0)
                // The file is shorter than the player was told.
                throw DataSourceException(
                    EOFException(), PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
                )
            }
            readAhead.flip()
        }
        val read = minOf(length, readAhead.remaining())
        readAhead.get(buffer, offset, read)
        bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            closeQuietly()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun closeQuietly() {
        val channel = channel ?: return
        this.channel = null
        try {
            channel.close()
        } catch (_: IOException) {
            // Nothing more can be done about a channel that does not close.
        }
    }

    private fun toDataSourceException(e: IOException): DataSourceException =
        DataSourceException(
            e,
            when (e) {
                is NoSuchFileException, is java.io.FileNotFoundException ->
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                is AccessDeniedException -> PlaybackException.ERROR_CODE_IO_NO_PERMISSION
                else -> PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            }
        )

    companion object {
        private const val READ_AHEAD_SIZE = 128 * 1024
    }

    /** Hands out a source that opens its channel with [openChannel]. */
    class Factory(private val openChannel: () -> SeekableByteChannel) : DataSource.Factory {
        constructor(path: Path) : this({ path.newViewerByteChannel() })

        override fun createDataSource(): DataSource = PathDataSource(openChannel)
    }
}
