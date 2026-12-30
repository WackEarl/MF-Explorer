/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.ManagedConnectionCache
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.provider.common.ReleasingSeekableByteChannel
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.common.withValidEntryNames
import me.zhanghai.android.files.util.closeSafe
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteResourceInfo
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import java8.nio.file.Path as Java8Path

object Client {
    @Volatile
    lateinit var authenticator: Authenticator

    private const val CONNECT_TIMEOUT_MILLIS = 15_000
    private const val SOCKET_TIMEOUT_MILLIS = 30_000

    private val clients = ManagedConnectionCache<Authority, SFTPClient>(
        isOpen = { it.sftpEngine.subsystem.isOpen },
        close = { it.closeSafe() }
    )

    private val directoryFileAttributesCache =
        Collections.synchronizedMap(WeakHashMap<Path, FileAttributes>())

    @Throws(ClientException::class)
    fun access(path: Path, flags: Set<OpenMode>) {
        withClient(path.authority) { client ->
            val file = open(client, path, flags, FileAttributes.EMPTY)
            try {
                file.close()
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
    }

    @Throws(ClientException::class)
    fun lstat(path: Path): FileAttributes {
        return withClient(path.authority) { client ->
            synchronized(directoryFileAttributesCache) {
                directoryFileAttributesCache[path]?.let {
                    return@withClient it.also { directoryFileAttributesCache -= path }
                }
            }
            try {
                client.lstat(path.remotePath)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
    }

    @Throws(ClientException::class)
    fun mkdir(path: Path, attributes: FileAttributes) {
        withClient(path.authority) { client ->
            try {
                client.sftpEngine.makeDir(path.remotePath, attributes)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(ClientException::class)
    private fun open(
        client: SFTPClient,
        path: Path,
        flags: Set<OpenMode>,
        attributes: FileAttributes
    ): RemoteFile {
        return try {
            client.open(path.remotePath, flags, attributes)
        } catch (e: IOException) {
            throw ClientException(e)
        }
    }

    @Throws(ClientException::class)
    fun openByteChannel(
        path: Path,
        flags: Set<OpenMode>,
        attributes: FileAttributes
    ): SeekableByteChannel {
        val lease = acquireClient(path.authority)
        val file = try {
            open(lease.value, path, flags, attributes)
        } catch (e: Throwable) {
            lease.close()
            throw e
        }
        return ReleasingSeekableByteChannel(
            NotifyEntryModifiedSeekableByteChannel(
                FileByteChannel(file, flags.contains(OpenMode.APPEND)), path as Java8Path
            ),
            lease::close
        )
    }

    @Throws(ClientException::class)
    fun readlink(path: Path): String {
        return withClient(path.authority) { client ->
            try {
                client.readlink(path.remotePath)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
    }

    @Throws(ClientException::class)
    fun realpath(path: Path): Path {
        val realPath = withClient(path.authority) { client ->
            try {
                client.canonicalize(path.remotePath)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
        return path.resolve(realPath)
    }

    @Throws(ClientException::class)
    fun remove(path: Path) {
        val attributes = lstat(path)
        val isDirectory = attributes.type == FileMode.Type.DIRECTORY
        if (isDirectory) {
            rmdir(path)
        } else {
            unlink(path)
        }
    }

    fun rename(path: Path, newPath: Path, overwrite: Boolean = false) {
        if (newPath.authority != path.authority) {
            throw ClientException(
                SFTPException(Response.StatusCode.FAILURE, "Paths aren't on the same authority")
            )
        }
        withClient(path.authority) { client ->
            try {
                if (overwrite) {
                    client.rename(
                        path.remotePath, newPath.remotePath, setOf(RenameFlags.OVERWRITE)
                    )
                } else {
                    client.rename(path.remotePath, newPath.remotePath)
                }
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
        directoryFileAttributesCache -= path
        directoryFileAttributesCache -= newPath
        LocalWatchService.onEntryDeleted(path as Java8Path)
        LocalWatchService.onEntryCreated(newPath as Java8Path)
    }

    @Throws(ClientException::class)
    fun rmdir(path: Path) {
        try {
            withClient(path.authority) { client ->
                try {
                    client.rmdir(path.remotePath)
                } catch (e: IOException) {
                    throw ClientException(e)
                }
            }
        } finally {
            // The server may have deleted it even if the reply got lost.
            directoryFileAttributesCache -= path
        }
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(ClientException::class)
    fun scandir(path: Path): List<Path> {
        val files = withClient(path.authority) { client ->
            try {
                client.ls(path.remotePath)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
        return resolveListedFiles(path, files)
    }

    internal fun resolveListedFiles(path: Path, files: List<RemoteResourceInfo>): List<Path> =
        files.asSequence()
            .withValidEntryNames(path as ByteStringListPath<*>) { it.name.toByteString() }
            .map { file ->
                // The attributes here are from lstat().
                // https://github.com/openssh/openssh-portable/blob/71241fc05db4bbb11bb29340b44b92e2575373d8/sftp-server.c#L1110
                path.resolve(file.name).also { directoryFileAttributesCache[it] = file.attributes }
            }
            .toList()

    @Throws(ClientException::class)
    fun setstat(path: Path, attributes: FileAttributes) {
        withClient(path.authority) { client ->
            try {
                client.setattr(path.remotePath, attributes)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
        directoryFileAttributesCache -= path
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(ClientException::class)
    fun stat(path: Path): FileAttributes {
        return withClient(path.authority) { client ->
            synchronized(directoryFileAttributesCache) {
                directoryFileAttributesCache[path]?.let {
                    if (it.type != FileMode.Type.SYMLINK) {
                        return@withClient it.also { directoryFileAttributesCache -= path }
                    }
                }
            }
            try {
                client.stat(path.remotePath)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
    }

    @Throws(ClientException::class)
    fun symlink(link: Path, target: String) {
        withClient(link.authority) { client ->
            try {
                client.symlink(link.remotePath, target)
            } catch (e: IOException) {
                throw ClientException(e)
            }
        }
        LocalWatchService.onEntryCreated(link as Java8Path)
    }

    @Throws(ClientException::class)
    fun unlink(path: Path) {
        try {
            withClient(path.authority) { client ->
                try {
                    client.rm(path.remotePath)
                } catch (e: IOException) {
                    throw ClientException(e)
                }
            }
        } finally {
            // The server may have deleted it even if the reply got lost.
            directoryFileAttributesCache -= path
        }
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    /**
     * Forgets the cached clients, closing idle ones immediately and closing in-use ones when their
     * active operations finish, see RemoteConnectionInvalidator.
     */
    fun dropCachedClients() {
        clients.dropAll()
    }

    @Throws(ClientException::class)
    private fun acquireClient(authority: Authority): ManagedConnectionCache<Authority, SFTPClient>.Lease =
        clients.acquire(authority) { createClient(authority) }

    @Throws(ClientException::class)
    private inline fun <R> withClient(authority: Authority, block: (SFTPClient) -> R): R =
        acquireClient(authority).use { block(it.value) }

    @Throws(ClientException::class)
    private fun createClient(authority: Authority): SFTPClient {
        val authentication = authenticator.getAuthentication(authority)
            ?: throw ClientException("No authentication found for $authority")
        val sshClient = SSHClient().apply {
            addHostKeyVerifier(HostKeys)
            connectTimeout = CONNECT_TIMEOUT_MILLIS
            timeout = SOCKET_TIMEOUT_MILLIS
        }
        try {
            sshClient.connect(authority.host, authority.port)
        } catch (e: IOException) {
            sshClient.closeSafe()
            throw ClientException(e)
        }
        try {
            sshClient.auth(authority.username, authentication.toAuthMethod())
        } catch (e: UserAuthException) {
            sshClient.closeSafe()
            throw ClientException(e)
        } catch (e: TransportException) {
            sshClient.closeSafe()
            throw ClientException(e)
        }
        return try {
            newSftpClient(sshClient, sshClient.transport.serverVersion)
        } catch (e: IOException) {
            sshClient.closeSafe()
            throw ClientException(e)
        }
    }

    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
    }
}
