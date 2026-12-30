/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2PacketHeader
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.mssmb2.copy.CopyChunkRequest
import com.hierynomus.mssmb2.copy.CopyChunkResponse
import com.hierynomus.protocol.commons.buffer.Buffer
import com.hierynomus.smb.SMBBuffer
import com.hierynomus.smbj.ProgressListener
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.ShareAccessor
import com.hierynomus.smbj.share.StatusHandler
import java.io.InterruptedIOException

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/cd0162e4-7650-4293-8a2a-d696923203ef
/**
 * Returns false, with nothing copied, if the server cannot copy on its own and the caller has to
 * copy through streams instead.
 */
@Throws(InterruptedIOException::class, SMBRuntimeException::class)
internal fun File.serverCopy(
    sourceOffset: Long,
    target: File,
    targetOffset: Long,
    length: Long,
    listener: ProgressListener?
): Boolean =
    copyInServerChunks(length, listener) {
        val resumeKey = requestResumeKey()
        val copyChunks: (List<ServerCopyChunk>) -> ServerCopyResult = { chunks ->
            val request = CopyChunkRequest(
                resumeKey,
                chunks.map {
                    CopyChunkRequest.Chunk(
                        sourceOffset + it.offset, targetOffset + it.offset, it.length
                    )
                }
            )
            val (responseHeader, response) = target.serverCopyChunk(request)
            ServerCopyResult(
                responseHeader.statusCode, response.chunksWritten, response.chunkBytesWritten,
                response.totalBytesWritten
            )
        }
        copyChunks
    }

/** A part of the data to copy, [offset] being relative to the start of the copy. */
internal data class ServerCopyChunk(val offset: Long, val length: Long)

/**
 * The answer to one copy request. With STATUS_INVALID_PARAMETER the other values are the limits of
 * the server instead of what was written.
 */
internal data class ServerCopyResult(
    val statusCode: Long,
    val chunksWritten: Long,
    val chunkBytesWritten: Long,
    val totalBytesWritten: Long
)

@Throws(InterruptedIOException::class, SMBRuntimeException::class)
internal fun copyInServerChunks(
    length: Long,
    listener: ProgressListener?,
    open: () -> (List<ServerCopyChunk>) -> ServerCopyResult
): Boolean {
    if (length == 0L) {
        return true
    }
    var totalBytesWritten = 0L
    try {
        val copyChunks = open()
        var limits = ServerCopyLimits.DEFAULT
        while (totalBytesWritten < length) {
            val chunks = createServerCopyChunks(
                totalBytesWritten, length - totalBytesWritten, limits
            )
            val result = copyChunks(chunks)
            if (result.statusCode == NtStatus.STATUS_INVALID_PARAMETER.value) {
                limits = limits.adopt(result)
            } else {
                totalBytesWritten += result.writtenOf(chunks)
                listener?.onProgressChanged(totalBytesWritten, length)
            }
            throwIfInterrupted()
        }
    } catch (e: SMBApiException) {
        if (totalBytesWritten == 0L && e.statusCode in SERVER_COPY_UNSUPPORTED_STATUSES) {
            return false
        }
        throw e
    }
    return true
}

private fun ServerCopyResult.writtenOf(chunks: List<ServerCopyChunk>): Long {
    val requested = chunks.sumOf { it.length }
    if (totalBytesWritten !in 1..requested) {
        throw SMBRuntimeException(
            "Server copy wrote $totalBytesWritten of $requested requested bytes"
        )
    }
    return totalBytesWritten
}

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/a1935898-6a86-4491-a8a3-942ec83b75a4
private data class ServerCopyLimits(
    val maxNumberOfChunks: Long,
    val maxChunkSize: Long,
    val maxRequestSize: Long,
    val isFromServer: Boolean = false
) {
    /** Takes over the limits of the server, which may only lower the default ones, and only once. */
    fun adopt(result: ServerCopyResult): ServerCopyLimits {
        val limits = ServerCopyLimits(
            result.chunksWritten.coerceAtMost(DEFAULT.maxNumberOfChunks),
            result.chunkBytesWritten.coerceAtMost(result.totalBytesWritten)
                .coerceAtMost(DEFAULT.maxChunkSize),
            result.totalBytesWritten.coerceAtMost(DEFAULT.maxRequestSize),
            true
        )
        val isUsable = limits.maxNumberOfChunks > 0 && limits.maxChunkSize > 0 &&
            limits.maxRequestSize > 0
        if (isFromServer || !isUsable) {
            throw SMBRuntimeException("Server rejected the server copy request")
        }
        return limits
    }

    companion object {
        val DEFAULT = ServerCopyLimits(16, 1024 * 1024L, 16 * 1024 * 1024L)
    }
}

@Throws(InterruptedIOException::class)
private fun throwIfInterrupted() {
    if (Thread.interrupted()) {
        throw InterruptedIOException()
    }
}

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/5c03c9d6-15de-48a2-9835-8fb37f8a79d8
// Not part of NtStatus.
// @see https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-erref/596a1078-e883-4972-9bbc-49e60bebca55
internal const val STATUS_INVALID_DEVICE_REQUEST = 0xC0000010L

private val SERVER_COPY_UNSUPPORTED_STATUSES = longArrayOf(
    NtStatus.STATUS_NOT_SUPPORTED.value, STATUS_INVALID_DEVICE_REQUEST
)

private const val FSCTL_SRV_REQUEST_RESUME_KEY = 0x00140078

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/594abdf9-c122-4951-aba9-577b714674c4
@Throws(SMBRuntimeException::class)
private fun File.requestResumeKey(): ByteArray? {
    val buffer = SMBBuffer(ioctl(FSCTL_SRV_REQUEST_RESUME_KEY, true, ByteArray(0), 0, 0))
    return buffer.readRawBytes(24)
}

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/676ae4b4-6758-4930-9f73-f0853fcad081
private fun createServerCopyChunks(
    offset: Long,
    length: Long,
    limits: ServerCopyLimits
): List<ServerCopyChunk> {
    val chunks = mutableListOf<ServerCopyChunk>()
    var requestSize = 0L
    val length = length.coerceAtMost(limits.maxRequestSize)
    while (chunks.size < limits.maxNumberOfChunks && requestSize < length) {
        val chunkSize = limits.maxChunkSize.coerceAtMost(length - requestSize)
        chunks.add(ServerCopyChunk(offset + requestSize, chunkSize))
        requestSize += chunkSize
    }
    return chunks
}

private val SERVER_COPY_CHUNK_STATUS_HANDLER = StatusHandler {
    it == NtStatus.STATUS_SUCCESS.value || it == NtStatus.STATUS_INVALID_PARAMETER.value
}

// @see https://docs.microsoft.com/en-us/openspecs/windows_protocols/ms-smb2/5c03c9d6-15de-48a2-9835-8fb37f8a79d8
@Throws(SMBRuntimeException::class)
private fun File.serverCopyChunk(
    request: CopyChunkRequest
): Pair<SMB2PacketHeader, CopyChunkResponse> {
    // FSCTL_SRV_COPYCHUNK and FSCTL_SRV_COPYCHUNK_WRITE FSCTL codes are used for performing server
    // side copy operations. These FSCTLs are issued by the application against an open handle to
    // the target file.
    val share = diskShare
    val buffer = SMBBuffer()
    request.write(buffer)
    //val readTimeout = share.readTimeout
    val readTimeout = share.treeConnect.config.readTimeout
    val ioctlResponse = ShareAccessor.ioctl(
        share, fileId, CopyChunkRequest.getCtlCode(), true, buffer.array(), buffer.rpos(),
        buffer.available(), SERVER_COPY_CHUNK_STATUS_HANDLER, readTimeout
    )
    if (ioctlResponse.error != null) {
        throw SMBApiException(ioctlResponse.header, "FSCTL_SRV_COPYCHUNK failed")
    }
    val response = CopyChunkResponse()
    try {
        response.read(SMBBuffer(ioctlResponse.outputBuffer))
    } catch (e: Buffer.BufferException) {
        throw SMBRuntimeException(e)
    }
    return ioctlResponse.header to response
}
