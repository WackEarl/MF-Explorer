/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.FileTime
import java8.nio.file.attribute.PosixFileAttributeView
import me.zhanghai.android.files.provider.common.createDirectory
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.getFileAttributeView
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.getOwner
import me.zhanghai.android.files.provider.common.isDirectory
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.provider.common.isReadable
import me.zhanghai.android.files.provider.common.isRegularFile
import me.zhanghai.android.files.provider.common.isWritable
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.readSymbolicLink
import me.zhanghai.android.files.provider.common.setLastModifiedTime
import me.zhanghai.android.files.provider.common.size
import org.apache.ftpserver.ftplet.FtpFile
import org.apache.ftpserver.ftplet.User
import org.apache.ftpserver.usermanager.impl.WriteRequest
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import me.zhanghai.android.files.util.logFailure

class ProviderFtpFile(
    private val path: Path,
    private val relativePath: Path,
    private val user: User
) : Comparable<ProviderFtpFile>, FtpFile {
    override fun getAbsolutePath(): String {
        val path = relativePath.toString()
        return "/$path"
    }

    override fun getName(): String {
        val name = relativePath.fileName.toString()
        return if (name.isNotEmpty()) name else "/"
    }

    override fun isHidden(): Boolean = false

    override fun isDirectory(): Boolean = !isTrash && path.isDirectory()

    /** The trash folder and everything in it is not visible to FTP clients. */
    private val isTrash: Boolean
        get() = TrashLocations.isInTrash(path) || resolvesIntoTrash()

    /**
     * Whether [path] leads into the trash through a symbolic link, for example a link outside
     * the trash that points into it. Such a path does not contain the trash name itself.
     * If the links of the path cannot be resolved, for example because a link cannot be read
     * or links form a loop, the path is treated as in the trash and refused.
     */
    private fun resolvesIntoTrash(): Boolean {
        if (!path.isAbsolute) {
            return false
        }
        val resolved = try {
            resolveSymbolicLinks(path)
        } catch (e: IOException) {
            return true
        } catch (e: UnsupportedOperationException) {
            return true
        }
        return resolved != path && TrashLocations.isInTrash(resolved)
    }

    override fun isFile(): Boolean = !isTrash && path.isRegularFile()

    override fun doesExist(): Boolean = !isTrash && path.exists()

    override fun isReadable(): Boolean = !isTrash && path.isReadable

    override fun isWritable(): Boolean {
        // The trash is not only hidden but also protected: clients that know its fixed name
        // must not write, rename or delete anything in it.
        if (isTrash) {
            return false
        }
        if (user.authorize(WriteRequest(absolutePath)) == null) {
            return false
        }
        return !path.exists() || path.isWritable
    }

    override fun isRemovable(): Boolean {
        if (isTrash) {
            return false
        }
        if (relativePath.nameCount == 1 && relativePath.getName(0).toString().isEmpty()) {
            return false
        }
        if (user.authorize(WriteRequest(absolutePath)) == null) {
            return false
        }
        return path.parent.isWritable
    }

    override fun getOwnerName(): String =
        try {
            path.getOwner().name
        } catch (ignored: UnsupportedOperationException) {
            null
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in getOwnerName")
            null
        } ?: "user"

    override fun getGroupName(): String {
        val attributeView = path.getFileAttributeView(PosixFileAttributeView::class.java)
        return if (attributeView != null) {
            try {
                attributeView.readAttributes().group().name
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in getGroupName")
                null
            }
        } else {
            null
        } ?: "group"
    }

    override fun getLinkCount(): Int = if (isDirectory) 3 else 1

    override fun getLastModified(): Long =
        try {
            path.getLastModifiedTime().toMillis()
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in getLastModified")
            0
        }

    override fun setLastModified(time: Long): Boolean =
        if (!isWritable) {
            false
        } else {
            try {
                path.setLastModifiedTime(FileTime.fromMillis(time))
                true
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in setLastModified")
                false
            }
        }

    override fun getSize(): Long =
        try {
            path.size()
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in getSize")
            0
        }

    override fun getPhysicalFile(): Path = path

    override fun mkdir(): Boolean =
        if (!isWritable) {
            false
        } else {
            try {
                path.createDirectory()
                true
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in mkdir")
                false
            }
        }

    override fun delete(): Boolean =
        if (!isRemovable) {
            false
        } else {
            try {
                path.delete()
                true
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in delete")
                false
            }
        }

    override fun move(destination: FtpFile): Boolean {
        if ((destination as ProviderFtpFile).isTrash) {
            return false
        }
        if (!(isRemovable && destination.isWritable)) {
            return false
        }
        val targetPath = (destination as ProviderFtpFile).path
        return try {
            path.moveTo(targetPath)
            true
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in move")
            false
        }
    }

    override fun listFiles(): List<ProviderFtpFile>? =
        try {
            path.newDirectoryStream().use { directoryStream ->
                directoryStream
                    .filterNot { TrashLocations.isTrashDirectory(path.resolve(it)) }
                    .map { ProviderFtpFile(path.resolve(it), relativePath.resolve(it), user) }
                    .sorted()
            }
        } catch (e: DirectoryIteratorException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in listFiles")
            null
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in listFiles")
            null
        }

    @Throws(IOException::class)
    override fun createOutputStream(offset: Long): OutputStream {
        if (!isWritable) {
            throw IOException("Not writable: $absolutePath")
        }
        return if (offset == 0L) {
            path.newOutputStream()
        } else {
            val channel = path.newByteChannel(StandardOpenOption.WRITE)
            var successful = false
            try {
                val size = channel.size()
                if (offset <= size) {
                    if (offset < size) {
                        channel.truncate(offset)
                    }
                    channel.position(offset)
                } else {
                    channel.position(offset - 1)
                    channel.write(ByteBuffer.allocate(1))
                }
                val outputStream = channel.newOutputStream()
                successful = true
                outputStream
            } finally {
                if (!successful) {
                    channel.close()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun createInputStream(offset: Long): InputStream {
        if (isTrash) {
            throw IOException("Not found: $absolutePath")
        }
        return if (offset == 0L) {
            path.newInputStream()
        } else {
            val channel = path.newByteChannel()
            var successful = false
            try {
                channel.position(offset)
                val inputStream = channel.newInputStream()
                successful = true
                inputStream
            } finally {
                if (!successful) {
                    channel.close()
                }
            }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (javaClass != other?.javaClass) {
            return false
        }
        other as ProviderFtpFile
        return path == other.path
    }

    override fun hashCode(): Int = path.hashCode()

    override fun compareTo(other: ProviderFtpFile): Int = path.compareTo(other.path)
}

private const val FAILURE_LOG_TAG = "ProviderFtpFile"

private const val MAX_SYMBOLIC_LINKS = 40

/**
 * [path] with every symbolic link in it replaced by its target, also links in the middle of the
 * path. Components that do not exist are kept as they are.
 */
@Throws(IOException::class)
private fun resolveSymbolicLinks(path: Path): Path {
    val pending = ArrayDeque<String>()
    for (index in 0 until path.nameCount) {
        pending.addLast(path.getName(index).toString())
    }
    var resolved: Path = path.root ?: path
    var links = 0
    while (pending.isNotEmpty()) {
        val name = pending.removeFirst()
        if (name.isEmpty() || name == ".") {
            continue
        }
        if (name == "..") {
            resolved = resolved.parent ?: resolved
            continue
        }
        val next = resolved.resolve(name)
        val isLink = try {
            next.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .isSymbolicLink
        } catch (e: NoSuchFileException) {
            // Components that do not exist are kept as they are.
            false
        }
        if (!isLink) {
            resolved = next
            continue
        }
        if (++links > MAX_SYMBOLIC_LINKS) {
            throw IOException("Too many symbolic links: $path")
        }
        val target = next.readSymbolicLink()
        if (target.isAbsolute) {
            resolved = target.root ?: resolved
        }
        for (index in target.nameCount - 1 downTo 0) {
            pending.addFirst(target.getName(index).toString())
        }
    }
    return resolved
}
