/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import android.system.OsConstants
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.forMoveOf
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.requireNotAtomicMove
import me.zhanghai.android.files.provider.common.Move
import me.zhanghai.android.files.provider.common.checkExistingTarget
import me.zhanghai.android.files.provider.common.moveByRenameOrCopy
import me.zhanghai.android.files.provider.common.tempCopyFileName
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.linux.syscall.Constants
import me.zhanghai.android.files.provider.linux.syscall.StructStat
import me.zhanghai.android.files.provider.linux.syscall.StructTimespec
import me.zhanghai.android.files.provider.linux.syscall.Syscall
import me.zhanghai.android.files.provider.linux.syscall.SyscallException
import java.io.IOException
import java.io.InterruptedIOException
import me.zhanghai.android.files.util.logFailure

internal object LinuxCopyMove {
    private const val SEND_FILE_COUNT = 8 * 1024

    private val XATTR_NAME_PREFIX_USER = "user.".toByteString()

    @Throws(IOException::class)
    fun copy(source: ByteString, target: ByteString, copyOptions: CopyOptions) {
        requireNotAtomicMove(copyOptions)
        val sourceStat = try {
            if (copyOptions.noFollowLinks) Syscall.lstat(source) else Syscall.stat(source)
        } catch (e: SyscallException) {
            throw e.toFileSystemException(source.toString())
        }
        val targetStat = try {
            Syscall.lstat(target)
        } catch (e: SyscallException) {
            if (e.errno != OsConstants.ENOENT) {
                throw e.toFileSystemException(target.toString())
            }
            // Ignored.
            null
        }
        if (checkExistingTarget(sourceStat, targetStat, source, target, copyOptions)) {
            return
        }
        // Symbolic links may not be supported so we cannot simply remove an existing target here.
        if (OsConstants.S_ISREG(sourceStat.st_mode)) {
            // Write beside an existing file and rename over it. Deleting first loses the old
            // file when the copy fails.
            val writePath = if (targetStat != null) tempSibling(target) else target
            val sourceFd = try {
                Syscall.open(source, OsConstants.O_RDONLY, 0)
            } catch (e: SyscallException) {
                throw e.toFileSystemException(source.toString())
            }
            try {
                var targetFlags = (OsConstants.O_WRONLY or OsConstants.O_TRUNC
                    or OsConstants.O_CREAT)
                if (writePath != target || !copyOptions.replaceExisting) {
                    targetFlags = targetFlags or OsConstants.O_EXCL
                }
                val targetFd = try {
                    Syscall.open(writePath, targetFlags, sourceStat.st_mode)
                } catch (e: SyscallException) {
                    e.maybeThrowInvalidFileNameException(target.toString())
                    throw e.toFileSystemException(writePath.toString())
                }
                var successful = false
                try {
                    val progressIntervalMillis = copyOptions.progressIntervalMillis
                    val progressListener = copyOptions.progressListener
                    var lastProgressMillis = System.currentTimeMillis()
                    var copiedSize = 0L
                    while (true) {
                        val sentSize = try {
                            Syscall.sendfile(targetFd, sourceFd, null, SEND_FILE_COUNT.toLong())
                        } catch (e: SyscallException) {
                            throw e.toFileSystemException(source.toString(), target.toString())
                        }
                        if (sentSize == 0L) {
                            break
                        }
                        copiedSize += sentSize
                        throwIfInterrupted()
                        val currentTimeMillis = System.currentTimeMillis()
                        if (progressListener != null
                            && currentTimeMillis >= lastProgressMillis + progressIntervalMillis) {
                            progressListener(copiedSize)
                            lastProgressMillis = currentTimeMillis
                            copiedSize = 0
                        }
                    }
                    progressListener?.invoke(copiedSize)
                    if (writePath != target) {
                        Syscall.rename(writePath, target)
                    }
                    successful = true
                } catch (e: SyscallException) {
                    throw e.toFileSystemException(source.toString(), target.toString())
                } finally {
                    try {
                        Syscall.close(targetFd)
                    } catch (e: SyscallException) {
                        throw e.toFileSystemException(target.toString())
                    } finally {
                        if (!successful) {
                            try {
                                Syscall.remove(writePath)
                            } catch (e: SyscallException) {
                                e.logFailure(FAILURE_LOG_TAG, "Cannot remove the partial copy")
                            }
                        }
                    }
                }
            } finally {
                try {
                    Syscall.close(sourceFd)
                } catch (e: SyscallException) {
                    throw e.toFileSystemException(source.toString())
                }
            }
        } else if (OsConstants.S_ISDIR(sourceStat.st_mode)) {
            if (targetStat != null && !OsConstants.S_ISDIR(targetStat.st_mode)) {
                val backup = tempSibling(target)
                try {
                    Syscall.rename(target, backup)
                } catch (e: SyscallException) {
                    throw e.toFileSystemException(target.toString())
                }
                try {
                    Syscall.mkdir(target, sourceStat.st_mode)
                    try {
                        Syscall.remove(backup)
                    } catch (e: SyscallException) {
                        e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
                    }
                } catch (e: SyscallException) {
                    try {
                        Syscall.rename(backup, target)
                    } catch (e2: SyscallException) {
                        e.addSuppressed(e2)
                    }
                    e.maybeThrowInvalidFileNameException(target.toString())
                    throw e.toFileSystemException(target.toString())
                }
            } else {
                try {
                    Syscall.mkdir(target, sourceStat.st_mode)
                } catch (e: SyscallException) {
                    if (e.errno != OsConstants.EEXIST || targetStat == null) {
                        e.maybeThrowInvalidFileNameException(target.toString())
                        throw e.toFileSystemException(target.toString())
                    }
                }
            }
            copyOptions.progressListener?.invoke(sourceStat.st_size)
        } else if (OsConstants.S_ISLNK(sourceStat.st_mode)) {
            val sourceTarget = try {
                Syscall.readlink(source)
            } catch (e: SyscallException) {
                throw e.toFileSystemException(source.toString())
            }
            val linkPath = if (targetStat != null) tempSibling(target) else target
            try {
                Syscall.symlink(sourceTarget, linkPath)
                if (linkPath != target) {
                    Syscall.rename(linkPath, target)
                }
            } catch (e: SyscallException) {
                if (linkPath != target) {
                    try {
                        Syscall.remove(linkPath)
                    } catch (e2: SyscallException) {
                        e.addSuppressed(e2)
                    }
                }
                e.maybeThrowInvalidFileNameException(target.toString())
                throw e.toFileSystemException(target.toString())
            }
            copyOptions.progressListener?.invoke(sourceStat.st_size)
        } else {
            throw FileSystemException(source.toString(), null, "st_mode ${sourceStat.st_mode}")
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from now
        // on.
        // Ownership should be copied before permissions so that special permission bits like
        // setuid work properly.
        try {
            if (copyOptions.copyAttributes) {
                Syscall.lchown(target, sourceStat.st_uid, sourceStat.st_gid)
            }
        } catch (e: SyscallException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
        }
        try {
            if (!OsConstants.S_ISLNK(sourceStat.st_mode)) {
                Syscall.chmod(target, sourceStat.st_mode)
            }
        } catch (e: SyscallException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
        }
        // TODO: Change modified time last?
        try {
            val times = arrayOf(
                if (copyOptions.copyAttributes) {
                    sourceStat.st_atim
                } else {
                    StructTimespec(0, Constants.UTIME_OMIT)
                }, sourceStat.st_mtim
            )
            Syscall.lutimens(target, times)
        } catch (e: SyscallException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
        }
        try {
            // TODO: Allow u+rw temporarily if we are to copy xattrs.
            val xattrNames = Syscall.llistxattr(source)
            for (xattrName in xattrNames) {
                if (!(copyOptions.copyAttributes || xattrName.startsWith(XATTR_NAME_PREFIX_USER))) {
                    continue
                }
                val xattrValue = Syscall.lgetxattr(target, xattrName)
                Syscall.lsetxattr(target, xattrName, xattrValue, 0)
            }
        } catch (e: SyscallException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
        }
    }

    @Throws(InterruptedIOException::class)
    private fun throwIfInterrupted() {
        if (Thread.interrupted()) {
            throw InterruptedIOException()
        }
    }

    /** A temporary file beside [target], named like the temporary files of the other providers. */
    internal fun tempSibling(target: ByteString): ByteString {
        val slash = target.lastIndexOf('/'.code.toByte())
        val parent = if (slash >= 0) target.substring(0, slash + 1) else ByteString.EMPTY
        val name = if (slash >= 0) target.substring(slash + 1) else target
        return parent + tempCopyFileName(name)
    }

    /**
     * The same file is identified by device and inode, so a hard link or another path to the
     * source is not copied onto itself.
     *
     * @see checkExistingTarget
     */
    @Throws(IOException::class)
    private fun checkExistingTarget(
        sourceStat: StructStat,
        targetStat: StructStat?,
        source: ByteString,
        target: ByteString,
        copyOptions: CopyOptions
    ): Boolean =
        checkExistingTarget(source, target, targetStat != null, sourceStat.st_size, copyOptions) {
            sourceStat.st_dev == targetStat!!.st_dev && sourceStat.st_ino == targetStat.st_ino
        }

    @Throws(IOException::class)
    fun move(source: ByteString, target: ByteString, copyOptions: CopyOptions) {
        val sourceStat = try {
            Syscall.lstat(source)
        } catch (e: SyscallException) {
            throw e.toFileSystemException(source.toString())
        }
        val targetStat = try {
            Syscall.lstat(target)
        } catch (e: SyscallException) {
            if (e.errno != OsConstants.ENOENT) {
                throw e.toFileSystemException(target.toString())
            }
            // Ignored.
            null
        }
        if (checkExistingTarget(sourceStat, targetStat, source, target, copyOptions)) {
            return
        }
        val moveOptions = copyOptions.forMoveOf(OsConstants.S_ISDIR(sourceStat.st_mode))
        moveByRenameOrCopy(LinuxMove(source, target, moveOptions), moveOptions, sourceStat.st_size)
    }

    private class LinuxMove(
        private val source: ByteString,
        private val target: ByteString,
        private val copyOptions: CopyOptions
    ) : Move {
        override fun rename(): Boolean =
            try {
                Syscall.rename(source, target)
                true
            } catch (e: SyscallException) {
                if (copyOptions.atomicMove) {
                    e.maybeThrowAtomicMoveNotSupportedException(source.toString(), target.toString())
                    e.maybeThrowInvalidFileNameException(target.toString())
                    throw e.toFileSystemException(source.toString(), target.toString())
                }
                false
            }

        override fun copy(copyOptions: CopyOptions) {
            LinuxCopyMove.copy(source, target, copyOptions)
        }

        override fun deleteSource() {
            try {
                Syscall.remove(source)
            } catch (e: SyscallException) {
                throw e.toFileSystemException(source.toString())
            }
        }

        override fun sourceExists(): Boolean =
            try {
                try {
                    Syscall.lstat(source)
                    true
                } catch (e: SyscallException) {
                    throw e.toFileSystemException(source.toString())
                }
            } catch (expected: NoSuchFileException) {
                false
            }

        override fun deleteTarget() {
            try {
                Syscall.remove(target)
            } catch (e: SyscallException) {
                throw e.toFileSystemException(target.toString())
            }
        }
    }
}

private const val FAILURE_LOG_TAG = "LinuxCopyMove"
