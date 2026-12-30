/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.Path as Java8Path
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.DelegateInputStream
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedOutputStream
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.common.withValidEntryNames
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPClientConfig
import org.apache.commons.net.ftp.FTPCmd
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import me.zhanghai.android.files.util.logFailure

object Client {
    private val TIMESTAMP_FORMATTER =
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT)
            .withChronology(IsoChronology.INSTANCE)
            .withZone(ZoneOffset.UTC)

    @Volatile
    lateinit var authenticator: Authenticator

    private const val CONNECT_TIMEOUT_MILLIS = 15_000
    private const val CONTROL_TIMEOUT_MILLIS = 30_000
    private const val DATA_TIMEOUT_MILLIS = 30_000

    private val clientPool = ClientPool<Authority, FTPClient>(
        isConnected = { it.isConnected },
        disconnect = { it.disconnect() },
        isAlive = { client ->
            try {
                client.sendNoOp()
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in acquireClient")
                false
            }
        },
        close = ::closeClient
    )

    /** Closes and forgets the idle pooled clients, see RemoteConnectionInvalidator. */
    fun dropIdleClients() {
        clientPool.clear()
    }

    private val directoryFilesCache = Collections.synchronizedMap(WeakHashMap<Path, FTPFile>())

    @Throws(IOException::class)
    private fun acquireClient(authority: Authority): FTPClient =
        clientPool.acquire(authority) { createClient(authority) }

    @Throws(IOException::class)
    private fun createClient(authority: Authority): FTPClient {
        val password = authenticator.getPassword(authority)
            ?: throw IOException("No password found for $authority")
        return authority.protocol.createClient().apply {
            // Without timeouts a server that stops answering blocks the call forever.
            connectTimeout = CONNECT_TIMEOUT_MILLIS
            defaultTimeout = CONTROL_TIMEOUT_MILLIS
            setDataTimeout(java.time.Duration.ofMillis(DATA_TIMEOUT_MILLIS.toLong()))
            if (this is FTPSClient) {
                isEndpointCheckingEnabled = true
            }
            configure(FTPClientConfig(""))
            // This has to be set before connect().
            controlEncoding = authority.encoding
            listHiddenFiles = true
            connect(authority.host, authority.port)
            soTimeout = CONTROL_TIMEOUT_MILLIS
            try {
                if (!FTPReply.isPositiveCompletion(replyCode)) {
                    throwNegativeReplyCodeException()
                }
                if (!login(authority.username, password)) {
                    throwNegativeReplyCodeException()
                }
            } catch (t: Throwable) {
                disconnect()
                throw t
            }
            // This has to be called after connect() despite being entirely local.
            if (authority.mode == Mode.PASSIVE) {
                enterLocalPassiveMode()
            }
            try {
                if (this is FTPSClient) {
                    // @see https://datatracker.ietf.org/doc/html/rfc4217#section-9
                    execPBSZ(0)
                    execPROT("P")
                }
                if (!setFileType(FTPClient.BINARY_FILE_TYPE)) {
                    throwNegativeReplyCodeException()
                }
            } catch (t: Throwable) {
                closeClient(this)
                throw t
            }
        }
    }

    private fun releaseClient(authority: Authority, client: FTPClient) {
        clientPool.release(authority, client)
    }

    private fun closeClient(client: FTPClient) {
        try {
            client.logout()
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in closeClient")
        }
        client.disconnect()
    }

    private inline fun <R> useClient(authority: Authority, block: (FTPClient) -> R): R {
        val client = acquireClient(authority)
        try {
            return client.disconnectUnlessInSync { block(client) }
        } finally {
            releaseClient(authority, client)
        }
    }

    @Throws(IOException::class)
    fun createDirectory(path: Path) {
        useClient(path.authority) { client ->
            if (!client.makeDirectory(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(IOException::class)
    fun createFile(path: Path) {
        storeFile(path).close()
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(IOException::class)
    fun delete(path: Path) {
        val file = listFile(path, true)
        delete(path, file.isDirectory)
    }

    @Throws(IOException::class)
    fun delete(path: Path, isDirectory: Boolean) {
        if (isDirectory) {
            deleteDirectory(path)
        } else {
            deleteFile(path)
        }
    }

    @Throws(IOException::class)
    fun deleteFile(path: Path) {
        try {
            useClient(path.authority) { client ->
                if (!client.deleteFile(path.remotePath)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        } finally {
            // The server may have deleted it even if the reply got lost.
            directoryFilesCache -= path
        }
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(IOException::class)
    fun deleteDirectory(path: Path) {
        try {
            useClient(path.authority) { client ->
                if (!client.removeDirectory(path.remotePath)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        } finally {
            // The server may have deleted it even if the reply got lost.
            directoryFilesCache -= path
        }
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(IOException::class)
    fun renameFile(source: Path, target: Path) {
        if (source.authority != target.authority) {
            throw IOException("Paths aren't on the same authority")
        }
        try {
            useClient(source.authority) { client ->
                if (!client.rename(source.remotePath, target.remotePath)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        } finally {
            // The server may have renamed it even if the reply got lost.
            directoryFilesCache -= source
            directoryFilesCache -= target
        }
        LocalWatchService.onEntryDeleted(source as Java8Path)
        LocalWatchService.onEntryCreated(target as Java8Path)
    }

    @Throws(IOException::class)
    fun retrieveFile(path: Path): InputStream {
        val authority = path.authority
        val client = acquireClient(authority)
        val inputStream = try {
            client.disconnectUnlessInSync {
                client.retrieveFileStream(path.remotePath) ?: client.throwNegativeReplyCodeException()
            }
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        return CompletePendingCommandInputStream(inputStream, authority, client)
    }

    @Throws(IOException::class)
    fun listDirectory(path: Path): List<Path> {
        useClient(path.authority) { client ->
            val files = client.mlistDirCompat(path.remotePath)
            // A refused or aborted listing only shows in the reply, not in the files.
            if (files == null || !FTPReply.isPositiveCompletion(client.replyCode)) {
                client.throwNegativeReplyCodeException()
            }
            return resolveListedFiles(path, files)
        }
    }

    internal fun resolveListedFiles(path: Path, files: Array<FTPFile>): List<Path> =
        files.asSequence()
            .filter { it.name != "." && it.name != ".." }
            .withValidEntryNames(path as ByteStringListPath<*>) { it.name.toByteString() }
            .map { file -> path.resolve(file.name).also { directoryFilesCache[it] = file } }
            .toList()

    @Throws(IOException::class)
    fun listFileOrNull(path: Path, noFollowLinks: Boolean): FTPFile? =
        try {
            // Called for every file of a job, so the parent is not listed to check a 501, which
            // some servers answer for a missing file.
            listFile(path, noFollowLinks, false)
        } catch (e: NegativeReplyCodeException) {
            // Any other refusal, such as a temporary one, does not say that the file is missing.
            if (e.replyCode != FTPReply.FILE_UNAVAILABLE &&
                e.replyCode != FTPReply.SYNTAX_ERROR_IN_ARGUMENTS
            ) {
                throw e
            }
            null
        }

    @Throws(IOException::class)
    fun listFile(path: Path, noFollowLinks: Boolean): FTPFile =
        listFile(path, noFollowLinks, true)

    @Throws(IOException::class)
    private fun listFile(path: Path, noFollowLinks: Boolean, lookUpInParent: Boolean): FTPFile {
        val file = listFileNoFollowLinks(path, noFollowLinks, lookUpInParent)
        if (!file.isSymbolicLink || noFollowLinks) {
            return file
        }
        val targetString = file.link ?: throw IOException("FTPFile.getLink() returned null: $file")
        val target = path.resolveSibling(targetString)
        return listFileNoFollowLinks(target, false, lookUpInParent)
    }

    @Throws(IOException::class)
    private fun listFileNoFollowLinks(
        path: Path,
        preserveCacheForSymbolicLink: Boolean,
        lookUpInParent: Boolean
    ): FTPFile {
        synchronized(directoryFilesCache) {
            directoryFilesCache[path]?.let {
                if (!(it.isSymbolicLink && preserveCacheForSymbolicLink)) {
                    directoryFilesCache -= path
                }
                return it
            }
        }
        useClient(path.authority) { client ->
            return client.mlistFileCompat(path.remotePath)
                ?: client.findUnfoundFile(path.remotePath, lookUpInParent)
        }
    }

    /**
     * Decides what it means that [pathname] could not be looked up, and returns it if the listing
     * of its parent has it after all.
     *
     * Without MLST the parent has been listed already, which succeeds when the name is not in it.
     * Some servers, such as Apache FtpServer, answer MLST for a missing file with 501. Then the
     * file only counts as missing if the listing of its parent succeeds without it, and not for a
     * name with a leading dot, which servers may hide.
     */
    @Throws(IOException::class)
    private fun FTPClient.findUnfoundFile(pathname: String, lookUpInParent: Boolean): FTPFile {
        val refusal = createNegativeReplyCodeException()
        val isMissing = if (!hasFeature(FTPCmd.MLST)) {
            FTPReply.isPositiveCompletion(replyCode)
        } else if (lookUpInParent && replyCode == FTPReply.SYNTAX_ERROR_IN_ARGUMENTS) {
            val file = File(pathname)
            val files = file.parent?.let { mlistDir(it) }
                ?.takeIf { FTPReply.isPositiveCompletion(replyCode) }
            val listed = files?.firstOrNull { it != null && it.name == file.name }
            if (listed != null) {
                return listed
            }
            files != null && !file.name.startsWith(".")
        } else {
            false
        }
        if (isMissing) {
            throw NegativeReplyCodeException(FTPReply.FILE_UNAVAILABLE, refusal.message.orEmpty())
        }
        throw refusal
    }

    @Throws(IOException::class)
    fun openByteChannel(path: Path, isAppend: Boolean): SeekableByteChannel {
        val authority = path.authority
        val client = acquireClient(authority)
        try {
            client.disconnectUnlessInSync {
                if (!client.hasFeature(FTPCmd.REST)) {
                    throw MissingFeatureException(FTPCmd.REST)
                }
            }
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        return NotifyEntryModifiedSeekableByteChannel(
            FileByteChannel(
                client, { releaseClient(authority, client) }, path.remotePath, isAppend
            ), path as Java8Path
        )
    }

    @Throws(IOException::class)
    fun setLastModifiedTime(path: Path, lastModifiedTime: Instant) {
        val lastModifiedTimeString = TIMESTAMP_FORMATTER.format(lastModifiedTime)
        useClient(path.authority) { client ->
            if (!client.setModificationTimeCompat(path.remotePath, lastModifiedTimeString)) {
                client.throwNegativeReplyCodeException()
            }
        }
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(IOException::class)
    fun storeFile(path: Path): OutputStream {
        val authority = path.authority
        val client = acquireClient(authority)
        val outputStream = try {
            client.disconnectUnlessInSync {
                client.storeFileStream(path.remotePath) ?: client.throwNegativeReplyCodeException()
            }
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        return NotifyEntryModifiedOutputStream(
            CompletePendingCommandOutputStream(outputStream, authority, client), path as Java8Path
        )
    }

    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
        fun resolveSibling(other: String): Path
    }

    /**
     * Asks for the server's reply as soon as the end of the data is reached, because an aborted
     * transfer ends the data just like a complete one. A negative reply fails the read that reached
     * the end and every later one, so that no caller takes a part of the file for all of it.
     */
    private class CompletePendingCommandInputStream(
        inputStream: InputStream,
        private val authority: Authority,
        private val client: FTPClient
    ) : DelegateInputStream(inputStream) {
        private var isEnded = false
        private var endFailure: IOException? = null
        private var isClosed = false

        @Throws(IOException::class)
        override fun read(): Int = readUntilEnd { super.read() }

        @Throws(IOException::class)
        override fun read(b: ByteArray): Int = readUntilEnd { super.read(b) }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            readUntilEnd { super.read(b, off, len) }

        @Throws(IOException::class)
        override fun skip(n: Long): Long = if (checkEnded()) 0 else super.skip(n)

        @Throws(IOException::class)
        override fun available(): Int = if (checkEnded()) 0 else super.available()

        private inline fun readUntilEnd(read: () -> Int): Int {
            if (checkEnded()) {
                return -1
            }
            // Not synchronized, so that a blocked read can be ended by closing the stream.
            val result = read()
            if (result == -1) {
                end()
            }
            return result
        }

        /** @return whether the end was reached and the server confirmed the transfer. */
        @Synchronized
        private fun checkEnded(): Boolean {
            endFailure?.let { throw it }
            if (isClosed && !isEnded) {
                throw IOException("Stream closed")
            }
            return isEnded
        }

        @Synchronized
        private fun end() {
            // Once closed, the client may already be in use for something else.
            if (checkEnded()) {
                return
            }
            isEnded = true
            try {
                client.disconnectUnlessInSync {
                    super.close()
                    if (!client.completePendingCommand()) {
                        client.throwNegativeReplyCodeException()
                    }
                }
            } catch (e: IOException) {
                endFailure = e
                throw e
            }
        }

        @Synchronized
        @Throws(IOException::class)
        override fun close() {
            if (isClosed) {
                return
            }
            isClosed = true
            try {
                if (!isEnded) {
                    client.disconnectUnlessInSync {
                        super.close()
                        if (!client.completePendingCommand()) {
                            // We may close the input stream before the file is fully read (may
                            // happen when decoding images) and it will result in an error reported
                            // here, but that's totally fine.
                            client.createNegativeReplyCodeException()
                                .logFailure(FAILURE_LOG_TAG, "Failure in close")
                        }
                    }
                }
            } finally {
                releaseClient(authority, client)
            }
        }
    }

    private class CompletePendingCommandOutputStream(
        outputStream: OutputStream,
        private val authority: Authority,
        private val client: FTPClient
    ) : DelegateOutputStream(outputStream) {
        private var isClosed = false

        @Synchronized
        @Throws(IOException::class)
        override fun close() {
            // Once closed, the client is released and may be disconnected or in use again.
            if (isClosed) {
                return
            }
            isClosed = true
            try {
                client.disconnectUnlessInSync {
                    super.close()
                    if (!client.completePendingCommand()) {
                        client.throwNegativeReplyCodeException()
                    }
                }
            } finally {
                releaseClient(authority, client)
            }
        }
    }
}

private const val FAILURE_LOG_TAG = "Client"
