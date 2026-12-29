/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs

import android.system.OsConstants
import java8.nio.file.AtomicMoveNotSupportedException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.FileSystemLoopException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.forMoveOf
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.requireNotAtomicMove
import me.zhanghai.android.files.provider.common.Move
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.StreamCopy
import me.zhanghai.android.files.provider.common.checkExistingTarget
import me.zhanghai.android.files.provider.common.copyStreams
import me.zhanghai.android.files.provider.common.moveByRenameOrCopy
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.tempCopyFileName
import me.zhanghai.android.files.provider.common.toInt
import me.zhanghai.android.files.provider.nfs.client.Client
import me.zhanghai.android.files.provider.nfs.client.ClientException
import me.zhanghai.android.files.provider.nfs.client.NfsStat
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import me.zhanghai.android.files.util.logFailure

internal object NfsCopyMove {
    /** Device and inode of a directory, the same for every path that leads to it. */
    private data class DirectoryId(val dev: Long, val ino: Long)

    /** What a copy below a followed link hands on to the children of a directory. */
    private data class FollowedLinks(val directories: Set<DirectoryId>, val linkCount: Int) {
        fun follow(link: NfsPath, attributes: NfsStat): FollowedLinks =
            enter(link, attributes).copy(linkCount = linkCount + 1)

        fun enter(directory: NfsPath, attributes: NfsStat): FollowedLinks {
            val id = attributes.directoryId ?: return this
            if (id in directories) {
                throw FileSystemLoopException(directory.toString())
            }
            return copy(directories = directories + id)
        }
    }

    @Throws(IOException::class)
    fun copy(source: NfsPath, target: NfsPath, copyOptions: CopyOptions) {
        copy(source, target, copyOptions, null)
    }

    private fun copy(
        source: NfsPath,
        target: NfsPath,
        copyOptions: CopyOptions,
        links: FollowedLinks?
    ) {
        requireNotAtomicMove(copyOptions)
        val sourceAttributes = try {
            Client.stat(source, copyOptions.noFollowLinks)
        } catch (e: ClientException) {
            throw e.toFileSystemException(source.toString())
        }
        val targetAttributes = try {
            Client.stat(target, true)
        } catch (e: ClientException) {
            val exception = e.toFileSystemException(target.toString())
            if (exception !is NoSuchFileException) {
                throw exception
            }
            null
        }
        if (checkExistingTarget(
                source, target, targetAttributes != null, sourceAttributes.size, copyOptions
            )) {
            return
        }
        val sourceType = PosixFileType.fromMode(sourceAttributes.mode)
        val sourceMode = PosixFileMode.fromInt(sourceAttributes.mode).toInt()
        // Before the target is touched: a directory that leads back is not copied at all.
        val linksBelow = if (sourceType == PosixFileType.DIRECTORY) {
            links?.enter(source, sourceAttributes)
        } else {
            null
        }
        when (sourceType) {
            PosixFileType.REGULAR_FILE ->
                copyFile(source, target, sourceAttributes, sourceMode, targetAttributes, copyOptions)
            PosixFileType.DIRECTORY -> {
                val mode = if (copyOptions.copyAttributes) {
                    sourceMode
                } else {
                    PosixFileMode.CREATE_DIRECTORY_DEFAULT.toInt()
                }
                val targetType = targetAttributes?.let { PosixFileType.fromMode(it.mode) }
                if (targetAttributes != null && targetType != PosixFileType.DIRECTORY) {
                    val backup = target.tempCopy()
                    try {
                        Client.rename(target, backup)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(target.toString())
                    }
                    try {
                        Client.mkdir(target, mode)
                        deleteIfExists(backup)
                    } catch (e: ClientException) {
                        try {
                            Client.rename(backup, target)
                        } catch (e2: ClientException) {
                            e.addSuppressed(e2)
                        }
                        throw e.toFileSystemException(target.toString())
                    }
                } else {
                    try {
                        Client.mkdir(target, mode)
                    } catch (e: ClientException) {
                        val exception = e.toFileSystemException(target.toString())
                        if (targetType != PosixFileType.DIRECTORY
                            || exception !is FileAlreadyExistsException) {
                            throw exception
                        }
                    }
                }
                copyOptions.progressListener?.invoke(sourceAttributes.size)
            }
            PosixFileType.SYMBOLIC_LINK ->
                copyFollowed(source, target, targetAttributes, copyOptions, links)
            else ->
                throw FileSystemException(source.toString(), null, sourceType.toString())
        }
        if (sourceType == PosixFileType.REGULAR_FILE || sourceType == PosixFileType.DIRECTORY) {
            copyAttributes(target, sourceAttributes, sourceMode, copyOptions.copyAttributes)
        }
        if (linksBelow != null) {
            copyChildren(source, target, copyOptions, linksBelow)
        }
    }

    /**
     * NFSv3 here does not create symlinks. Copy the file or tree the link points at instead of
     * failing the job. [links] is null outside of a followed link. Inside, it holds the
     * directories above the copy, so that a link leading back to one of them stops at once, and
     * the number of links followed, which also stops a cycle on a server without inode numbers.
     */
    private fun copyFollowed(
        source: NfsPath,
        target: NfsPath,
        targetAttributes: NfsStat?,
        copyOptions: CopyOptions,
        links: FollowedLinks?
    ) {
        if (links != null && links.linkCount >= 40) {
            throw FileSystemLoopException(source.toString())
        }
        val followed = try {
            Client.stat(source, false)
        } catch (e: ClientException) {
            throw e.toFileSystemException(source.toString())
        }
        val followedType = PosixFileType.fromMode(followed.mode)
        val followedMode = PosixFileMode.fromInt(followed.mode).toInt()
        when (followedType) {
            PosixFileType.REGULAR_FILE ->
                copyFile(source, target, followed, followedMode, targetAttributes, copyOptions)
            PosixFileType.DIRECTORY -> {
                val linksBelow = (links ?: startFollowing(source, target)).follow(source, followed)
                if (targetAttributes != null) {
                    deleteIfExists(target)
                }
                val mode = if (copyOptions.copyAttributes) {
                    followedMode
                } else {
                    PosixFileMode.CREATE_DIRECTORY_DEFAULT.toInt()
                }
                try {
                    Client.mkdir(target, mode)
                } catch (e: ClientException) {
                    throw e.toFileSystemException(target.toString())
                }
                copyAttributes(target, followed, followedMode, copyOptions.copyAttributes)
                copyOptions.progressListener?.invoke(followed.size)
                copyChildren(source, target, copyOptions, linksBelow)
            }
            PosixFileType.SYMBOLIC_LINK -> throw FileSystemLoopException(source.toString())
            else ->
                throw FileSystemException(source.toString(), null, followedType.toString())
        }
    }

    private fun copyChildren(
        source: NfsPath,
        target: NfsPath,
        copyOptions: CopyOptions,
        links: FollowedLinks
    ) {
        for (child in Client.list(source)) {
            val name = child.fileNameByteString ?: continue
            copy(child, target.resolve(name), copyOptions, links)
        }
    }

    /**
     * The state for the first link of a branch: every directory above [source], and above
     * [target] if it is on the same server, because a link to one of them leads back.
     */
    private fun startFollowing(source: NfsPath, target: NfsPath): FollowedLinks {
        var directories = generateSequence(source.parent) { it.parent }
        if (source.authority == target.authority) {
            directories += generateSequence(target.parent) { it.parent }
        }
        val ids = directories.mapNotNull {
            val attributes = try {
                Client.stat(it, false)
            } catch (e: ClientException) {
                throw e.toFileSystemException(it.toString())
            }
            attributes.directoryId
        }.toSet()
        return FollowedLinks(ids, 0)
    }

    /** Null if the server sends no inode number: nothing to compare then. */
    private val NfsStat.directoryId: DirectoryId?
        get() = if (ino != 0L) DirectoryId(dev, ino) else null

    @Throws(IOException::class)
    private fun copyFile(
        source: NfsPath,
        target: NfsPath,
        sourceAttributes: NfsStat,
        sourceMode: Int,
        targetAttributes: NfsStat?,
        copyOptions: CopyOptions
    ) {
        val writePath = if (targetAttributes != null) target.tempCopy() else target
        val mode = if (copyOptions.copyAttributes) {
            sourceMode
        } else {
            PosixFileMode.CREATE_FILE_DEFAULT.toInt()
        }
        var flags = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_TRUNC
        if (writePath != target || !copyOptions.replaceExisting) {
            flags = flags or OsConstants.O_EXCL
        }
        copyStreams(
            object : StreamCopy {
                override fun openSource(): InputStream =
                    try {
                        Client.openByteChannel(source, OsConstants.O_RDONLY, 0, false, false)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(source.toString())
                    }.newInputStream()

                override fun openTarget(): OutputStream =
                    try {
                        Client.openByteChannel(writePath, flags, mode, false, false)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(writePath.toString())
                    }.newOutputStream()

                // Writes are buffered and sent on close: check that all of them arrived.
                override fun writtenSize(): Long =
                    try {
                        Client.stat(writePath, false).size
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(writePath.toString())
                    }

                override fun commit() {
                    if (writePath != target) {
                        try {
                            Client.rename(writePath, target)
                        } catch (e: ClientException) {
                            throw e.toFileSystemException(target.toString())
                        }
                    }
                }

                override fun discard() {
                    try {
                        Client.delete(writePath)
                    } catch (e: ClientException) {
                        e.logFailure(FAILURE_LOG_TAG, "Failure in discard")
                    }
                }
            },
            copyOptions
        )
    }

    private fun copyAttributes(
        target: NfsPath,
        sourceAttributes: NfsStat,
        sourceMode: Int,
        copyAttributes: Boolean
    ) {
        try {
            if (copyAttributes) {
                Client.chmod(target, sourceMode)
                Client.chown(target, sourceAttributes.uid, sourceAttributes.gid)
            }
            val now = if (copyAttributes) null else Instant.now()
            Client.utimes(
                target,
                now?.epochSecond ?: sourceAttributes.atimeSec,
                now?.nano ?: sourceAttributes.atimeNsec,
                sourceAttributes.mtimeSec,
                sourceAttributes.mtimeNsec
            )
        } catch (e: ClientException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copyAttributes")
        }
    }

    @Throws(IOException::class)
    fun move(source: NfsPath, target: NfsPath, copyOptions: CopyOptions) {
        val sourceAttributes = try {
            Client.stat(source, true)
        } catch (e: ClientException) {
            throw e.toFileSystemException(source.toString())
        }
        val targetAttributes = try {
            Client.stat(target, true)
        } catch (e: ClientException) {
            val exception = e.toFileSystemException(target.toString())
            if (exception !is NoSuchFileException) {
                throw exception
            }
            null
        }
        if (checkExistingTarget(
                source, target, targetAttributes != null, sourceAttributes.size, copyOptions
            )) {
            return
        }
        val isDirectory =
            PosixFileType.fromMode(sourceAttributes.mode) == PosixFileType.DIRECTORY
        val moveOptions = copyOptions.forMoveOf(isDirectory)
        moveByRenameOrCopy(
            object : Move {
                override fun rename(): Boolean {
                    if (source.authority != target.authority) {
                        if (moveOptions.atomicMove) {
                            throw AtomicMoveNotSupportedException(
                                source.toString(), target.toString(),
                                "NFS rename stays on one server"
                            )
                        }
                        return false
                    }
                    try {
                        Client.rename(source, target)
                        return true
                    } catch (e: ClientException) {
                        if (moveOptions.atomicMove) {
                            throw e.toFileSystemException(source.toString(), target.toString())
                        }
                        return false
                    }
                }

                override fun copy(copyOptions: CopyOptions) {
                    NfsCopyMove.copy(source, target, copyOptions)
                }

                override fun deleteSource() {
                    try {
                        Client.delete(source)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(source.toString())
                    }
                }

                override fun sourceExists(): Boolean =
                    try {
                        try {
                            Client.stat(source, true)
                            true
                        } catch (e: ClientException) {
                            throw e.toFileSystemException(source.toString())
                        }
                    } catch (expected: NoSuchFileException) {
                        false
                    }

                override fun deleteTarget() {
                    try {
                        Client.delete(target)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(target.toString())
                    }
                }
            },
            moveOptions, sourceAttributes.size, fallbackReplaceExisting = true
        )
    }

    @Throws(IOException::class)
    private fun deleteIfExists(path: NfsPath) {
        try {
            Client.delete(path)
        } catch (e: ClientException) {
            val exception = e.toFileSystemException(path.toString())
            if (exception !is NoSuchFileException) {
                throw exception
            }
        }
    }

    private fun NfsPath.tempCopy(): NfsPath = resolveSibling(tempCopyFileName(fileNameByteString))
}

private const val FAILURE_LOG_TAG = "NfsCopyMove"
