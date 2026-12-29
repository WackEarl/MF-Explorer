/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.forMoveOf
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.requireNotAtomicMove
import me.zhanghai.android.files.provider.common.Move
import me.zhanghai.android.files.provider.common.StreamCopy
import me.zhanghai.android.files.provider.common.checkExistingTarget
import me.zhanghai.android.files.provider.common.copyStreams
import me.zhanghai.android.files.provider.common.moveByRenameOrCopy
import me.zhanghai.android.files.provider.common.tempCopyFileName
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.sftp.client.Client
import me.zhanghai.android.files.provider.sftp.client.ClientException
import me.zhanghai.android.files.util.enumSetOf
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import me.zhanghai.android.files.util.logFailure

internal object SftpCopyMove {
    @Throws(IOException::class)
    fun copy(source: SftpPath, target: SftpPath, copyOptions: CopyOptions) {
        requireNotAtomicMove(copyOptions)
        val sourceAttributes = try {
            if (copyOptions.noFollowLinks) Client.lstat(source) else Client.stat(source)
        } catch (e: ClientException) {
            throw e.toFileSystemException(source.toString())
        }
        if (!sourceAttributes.has(FileAttributes.Flag.MODE)) {
            throw FileSystemException(
                source.toString(), null, "Missing SSH_FILEXFER_ATTR_PERMISSIONS"
            )
        }
        val targetAttributes = try {
            Client.lstat(target)
        } catch (e: ClientException) {
            val exception = e.toFileSystemException(target.toString())
            if (exception !is NoSuchFileException) {
                throw exception
            }
            // Ignored.
            null
        }
        val sourceSize = if (sourceAttributes.has(FileAttributes.Flag.SIZE)) {
            sourceAttributes.size
        } else {
            0
        }
        if (checkExistingTarget(
                source, target, targetAttributes != null, sourceSize, copyOptions
            )) {
            return
        }
        // Symbolic links may not be supported so we cannot simply delete an existing target here.
        val sourceType = sourceAttributes.type
        val sourceModeAttributes = FileAttributes.Builder()
            .apply {
                if (sourceAttributes.has(FileAttributes.Flag.MODE)) {
                    withPermissions(sourceAttributes.mode.mask)
                }
            }
            .build()
        when (sourceType) {
            FileMode.Type.REGULAR -> {
                val writePath = if (targetAttributes != null) target.tempCopy() else target
                val targetFlags = enumSetOf(
                    OpenMode.WRITE, OpenMode.TRUNC, OpenMode.CREAT, OpenMode.EXCL
                )
                copyStreams(
                    object : StreamCopy {
                        override fun openSource(): InputStream =
                            try {
                                Client.openByteChannel(
                                    source, enumSetOf(OpenMode.READ), FileAttributes.EMPTY
                                )
                            } catch (e: ClientException) {
                                throw e.toFileSystemException(source.toString())
                            }.newInputStream()

                        override fun openTarget(): OutputStream =
                            try {
                                Client.openByteChannel(writePath, targetFlags, sourceModeAttributes)
                            } catch (e: ClientException) {
                                throw e.toFileSystemException(writePath.toString())
                            }.newOutputStream()

                        override fun commit() {
                            if (writePath != target) {
                                try {
                                    replaceWithTemp(writePath, target)
                                } catch (e: ClientException) {
                                    throw e.toFileSystemException(target.toString())
                                }
                            }
                        }

                        override fun discard() {
                            try {
                                Client.remove(writePath)
                            } catch (e: ClientException) {
                                e.logFailure(FAILURE_LOG_TAG, "Failure in discard")
                            }
                        }

                        override fun sourceCloseFailed(e: IOException): IOException =
                            ClientException(e).toFileSystemException(source.toString())

                        override fun targetCloseFailed(e: IOException): IOException =
                            ClientException(e).toFileSystemException(target.toString())
                    },
                    copyOptions
                )
            }
            FileMode.Type.DIRECTORY -> {
                if (targetAttributes != null
                    && targetAttributes.type != FileMode.Type.DIRECTORY) {
                    try {
                        Client.remove(target)
                    } catch (e: ClientException) {
                        val exception = e.toFileSystemException(target.toString())
                        if (exception !is NoSuchFileException) {
                            throw exception
                        }
                    }
                }
                try {
                    Client.mkdir(target, sourceModeAttributes)
                } catch (e: ClientException) {
                    val exception = e.toFileSystemException(target.toString())
                    if (targetAttributes?.type != FileMode.Type.DIRECTORY
                        || exception !is FileAlreadyExistsException) {
                        throw exception
                    }
                }
                copyOptions.progressListener?.invoke(sourceSize)
            }
            FileMode.Type.SYMLINK -> {
                val sourceTarget = try {
                    Client.readlink(source)
                } catch (e: ClientException) {
                    throw e.toFileSystemException(source.toString())
                }
                val linkPath = if (targetAttributes != null) target.tempCopy() else target
                try {
                    Client.symlink(linkPath, sourceTarget)
                    if (linkPath != target) {
                        try {
                            replaceWithTemp(linkPath, target)
                        } catch (e: ClientException) {
                            try {
                                Client.remove(linkPath)
                            } catch (e2: ClientException) {
                                e.addSuppressed(e2)
                            }
                            throw e.toFileSystemException(target.toString())
                        }
                    }
                } catch (e: ClientException) {
                    if (linkPath != target) {
                        try {
                            Client.remove(linkPath)
                        } catch (e2: ClientException) {
                            e.addSuppressed(e2)
                        }
                    }
                    throw e.toFileSystemException(target.toString())
                }
                copyOptions.progressListener?.invoke(sourceSize)
            }
            else -> throw FileSystemException(source.toString(), null, "type $sourceType")
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from now
        // on.
        if (sourceType != FileMode.Type.SYMLINK) {
            val attributes = FileAttributes.Builder()
                .apply {
                    if (copyOptions.copyAttributes
                        && sourceAttributes.has(FileAttributes.Flag.UIDGID)) {
                        withUIDGID(sourceAttributes.uid, sourceAttributes.gid)
                    }
                    if (sourceAttributes.type != FileMode.Type.SYMLINK
                        && sourceAttributes.has(FileAttributes.Flag.MODE)) {
                        withPermissions(sourceAttributes.mode.mask)
                    }
                    if (sourceAttributes.has(FileAttributes.Flag.ACMODTIME)) {
                        withAtimeMtime(
                            if (copyOptions.copyAttributes) {
                                sourceAttributes.atime
                            } else {
                                // We cannot leave atime unchanged in SFTP, but since we've just
                                // written the file, its atime is simply now.
                                Instant.now().epochSecond
                            }, sourceAttributes.mtime
                        )
                    }
                }
                .build()
            try {
                Client.setstat(target, attributes)
            } catch (e: ClientException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
            }
        }
    }

    @Throws(IOException::class)
    fun move(source: SftpPath, target: SftpPath, copyOptions: CopyOptions) {
        val sourceAttributes = try {
            Client.lstat(source)
        } catch (e: ClientException) {
            throw e.toFileSystemException(source.toString())
        }
        if (!sourceAttributes.has(FileAttributes.Flag.MODE)) {
            throw FileSystemException(
                source.toString(), null, "Missing SSH_FILEXFER_ATTR_PERMISSIONS"
            )
        }
        val targetAttributes = try {
            Client.lstat(target)
        } catch (e: ClientException) {
            val exception = e.toFileSystemException(target.toString())
            if (exception !is NoSuchFileException) {
                throw exception
            }
            // Ignored.
            null
        }
        val sourceSize = if (sourceAttributes.has(FileAttributes.Flag.SIZE)) {
            sourceAttributes.size
        } else {
            0
        }
        if (checkExistingTarget(
                source, target, targetAttributes != null, sourceSize, copyOptions
            )) {
            return
        }
        val moveOptions = copyOptions.forMoveOf(sourceAttributes.type == FileMode.Type.DIRECTORY)
        moveByRenameOrCopy(
            object : Move {
                override fun rename(): Boolean {
                    if (targetAttributes != null) {
                        try {
                            Client.rename(source, target, overwrite = true)
                            return true
                        } catch (e: ClientException) {
                            if (moveOptions.atomicMove) {
                                throw e.toFileSystemException(source.toString(), target.toString())
                            }
                        }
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
                    SftpCopyMove.copy(source, target, copyOptions)
                }

                override fun deleteSource() {
                    try {
                        Client.remove(source)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(source.toString())
                    }
                }

                override fun sourceExists(): Boolean =
                    try {
                        try {
                            Client.lstat(source)
                            true
                        } catch (e: ClientException) {
                            throw e.toFileSystemException(source.toString())
                        }
                    } catch (expected: NoSuchFileException) {
                        false
                    }

                override fun deleteTarget() {
                    try {
                        Client.remove(target)
                    } catch (e: ClientException) {
                        throw e.toFileSystemException(target.toString())
                    }
                }
            },
            moveOptions, sourceSize
        )
    }

    private fun SftpPath.tempCopy(): SftpPath = resolveSibling(tempCopyFileName(fileNameByteString))

    /** Puts [temp] in place of [target]. [target] is moved aside first if overwrite is unavailable. */
    private fun replaceWithTemp(temp: SftpPath, target: SftpPath) {
        try {
            Client.rename(temp, target, overwrite = true)
            return
        } catch (e: ClientException) {
            val backup = target.tempCopy()
            try {
                Client.rename(target, backup)
            } catch (e2: ClientException) {
                e.addSuppressed(e2)
                throw e
            }
            try {
                Client.rename(temp, target)
            } catch (e2: ClientException) {
                try {
                    Client.rename(backup, target)
                } catch (e3: ClientException) {
                    e2.addSuppressed(e3)
                }
                e.addSuppressed(e2)
                throw e
            }
            try {
                Client.remove(backup)
            } catch (e2: ClientException) {
                e2.logFailure(FAILURE_LOG_TAG, "Failure in replaceWithTemp")
            }
        }
    }
}

private const val FAILURE_LOG_TAG = "SftpCopyMove"
