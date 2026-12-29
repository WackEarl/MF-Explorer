/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import me.zhanghai.android.files.compat.nullInputStream
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.ByteBufferInputStream
import me.zhanghai.android.files.provider.common.readFully
import org.apache.commons.net.ftp.FTPClient
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

class FileByteChannel(
    private val client: FTPClient,
    private val releaseClient: (FTPClient) -> Unit,
    private val path: String,
    isAppend: Boolean
// Every FTP read is a new RETR, so a short read after a seek would only add one.
) : AbstractFileByteChannel(isAppend, joinCancelledRead = true, readExactAfterSeek = false) {
    private val clientLock = Any()

    private inline fun <R> useConnection(block: () -> R): R =
        synchronized(clientLock) {
            // After a disconnect, commons-net fails a transfer with a NullPointerException.
            if (!client.isConnected) {
                throw IOException("Connection is not open")
            }
            client.disconnectUnlessInSync(block)
        }

    @Throws(IOException::class)
    override fun onRead(position: Long, size: Int): ByteBuffer {
        val destination = ByteBuffer.allocate(size)
        useConnection {
            client.restartOffset = position
            val inputStream = client.retrieveFileStream(path)
                ?: client.throwNegativeReplyCodeException()
            val isCompleted: Boolean
            try {
                val limit = inputStream.use {
                    it.readFully(destination.array(), destination.arrayOffset(), size)
                }
                destination.limit(limit)
            } finally {
                isCompleted = client.completePendingCommand()
            }
            // We will likely close the input stream before the file is fully read and it will
            // result in a negative reply here, but that's totally fine for a full block. A short
            // block is only the end of the file if the server confirmed the transfer.
            if (destination.limit() < size && !isCompleted) {
                client.throwNegativeReplyCodeException()
            }
        }
        return destination
    }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        val sourcePosition = source.position()
        try {
            useConnection {
                client.restartOffset = position
                ByteBufferInputStream(source).use {
                    if (!client.storeFile(path, it)) {
                        client.throwNegativeReplyCodeException()
                    }
                }
            }
        } catch (e: IOException) {
            source.position(sourcePosition)
            throw e
        }
    }

    @Throws(IOException::class)
    override fun onAppend(source: ByteBuffer) {
        val sourcePosition = source.position()
        try {
            useConnection {
                ByteBufferInputStream(source).use {
                    if (!client.appendFile(path, it)) {
                        client.throwNegativeReplyCodeException()
                    }
                }
            }
        } catch (e: IOException) {
            source.position(sourcePosition)
            throw e
        }
    }

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        useConnection {
            client.restartOffset = size
            InputStream::class.nullInputStream().use {
                if (!client.storeFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long {
        val sizeString = useConnection {
            client.getSize(path) ?: client.throwNegativeReplyCodeException()
        }
        return sizeString.toLongOrNull() ?: throw IOException("Invalid size $sizeString")
    }

    @Throws(IOException::class)
    override fun onClose() {
        synchronized(clientLock) { releaseClient(client) }
    }
}
