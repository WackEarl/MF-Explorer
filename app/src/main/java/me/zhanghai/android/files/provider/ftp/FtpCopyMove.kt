/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp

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
import me.zhanghai.android.files.provider.ftp.client.Client
import me.zhanghai.android.files.provider.ftp.client.NegativeReplyCodeException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import me.zhanghai.android.files.util.logFailure
import org.apache.commons.net.ftp.FTPFile

internal object FtpCopyMove {
    @Throws(IOException::class)
    fun copy(source: FtpPath, target: FtpPath, copyOptions: CopyOptions) {
        requireNotAtomicMove(copyOptions)
        val sourceFile = try {
            Client.listFile(source, copyOptions.noFollowLinks)
        } catch (e: IOException) {
            throw e.toFileSystemExceptionForFtp(source.toString())
        }
        val targetFile = try {
            Client.listFileOrNull(target, true)
        } catch (e: IOException) {
            throw e.toFileSystemExceptionForFtp(target.toString())
        }
        val sourceSize = sourceFile.size
        if (checkExistingTarget(source, target, targetFile != null, sourceSize, copyOptions)) {
            return
        }
        // Rejected before the target is touched.
        if (sourceFile.isSymbolicLink) {
            throw UnsupportedOperationException("Cannot copy symbolic links")
        }
        // A file at the target stays in place until its replacement is complete.
        val replacesFile = deleteTargetDirectory(target, targetFile)
        when {
            sourceFile.isDirectory -> {
                try {
                    if (replacesFile) {
                        withTargetAside(target) { Client.createDirectory(target) }
                    } else {
                        Client.createDirectory(target)
                    }
                } catch (e: IOException) {
                    throw e.toFileSystemExceptionForFtp(target.toString())
                }
                copyOptions.progressListener?.invoke(sourceSize)
            }
            else -> {
                val writePath =
                    if (replacesFile) target.resolveSibling(tempCopyFileName(target.fileNameByteString))
                    else target
                copyStreams(
                    object : StreamCopy {
                        override fun openSource(): InputStream =
                            try {
                                Client.retrieveFile(source)
                            } catch (e: IOException) {
                                throw e.toFileSystemExceptionForFtp(source.toString())
                            }

                        override fun openTarget(): OutputStream =
                            try {
                                Client.storeFile(writePath)
                            } catch (e: IOException) {
                                throw e.toFileSystemExceptionForFtp(writePath.toString())
                            }

                        override fun commit() {
                            if (writePath != target) {
                                try {
                                    replace(writePath, target)
                                } catch (e: IOException) {
                                    throw e.toFileSystemExceptionForFtp(target.toString())
                                }
                            }
                        }

                        override fun discard() {
                            try {
                                Client.delete(writePath, sourceFile.isDirectory)
                            } catch (e: IOException) {
                                e.logFailure(FAILURE_LOG_TAG, "Failure in discard")
                            }
                        }

                        override fun sourceCloseFailed(e: IOException): IOException =
                            e.toFileSystemExceptionForFtp(source.toString())

                        override fun targetCloseFailed(e: IOException): IOException =
                            e.toFileSystemExceptionForFtp(target.toString())
                    },
                    copyOptions
                )
            }
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from now
        // on.
        val timestamp = sourceFile.timestamp
        if (timestamp != null) {
            try {
                Client.setLastModifiedTime(target, timestamp.toInstant())
            } catch (e: IOException) {
                e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
            }
        }
    }

    @Throws(IOException::class)
    fun move(source: FtpPath, target: FtpPath, copyOptions: CopyOptions) {
        val sourceFile = try {
            Client.listFile(source, copyOptions.noFollowLinks)
        } catch (e: IOException) {
            throw e.toFileSystemExceptionForFtp(source.toString())
        }
        val targetFile = try {
            Client.listFileOrNull(target, true)
        } catch (e: IOException) {
            throw e.toFileSystemExceptionForFtp(target.toString())
        }
        val sourceSize = sourceFile.size
        if (checkExistingTarget(source, target, targetFile != null, sourceSize, copyOptions)) {
            return
        }
        val replacesFile = deleteTargetDirectory(target, targetFile)
        val moveOptions = copyOptions.forMoveOf(sourceFile.isDirectory)
        moveByRenameOrCopy(
            object : Move {
                override fun rename(): Boolean {
                    try {
                        if (replacesFile) {
                            replace(source, target)
                        } else {
                            Client.renameFile(source, target)
                        }
                        return true
                    } catch (e: IOException) {
                        if (moveOptions.atomicMove) {
                            throw e.toFileSystemExceptionForFtp(source.toString(), target.toString())
                        }
                        return false
                    }
                }

                override fun copy(copyOptions: CopyOptions) {
                    FtpCopyMove.copy(source, target, copyOptions)
                }

                override fun deleteSource() {
                    try {
                        Client.delete(source, sourceFile.isDirectory)
                    } catch (e: IOException) {
                        throw e.toFileSystemExceptionForFtp(source.toString())
                    }
                }

                override fun sourceExists(): Boolean =
                    try {
                        try {
                            Client.listFile(source, true)
                            true
                        } catch (e: IOException) {
                            throw e.toFileSystemExceptionForFtp(source.toString())
                        }
                    } catch (expected: NoSuchFileException) {
                        false
                    }

                override fun deleteTarget() {
                    try {
                        Client.delete(target, sourceFile.isDirectory)
                    } catch (e: IOException) {
                        throw e.toFileSystemExceptionForFtp(target.toString())
                    }
                }
            },
            moveOptions, sourceSize
        )
    }

    /**
     * Deletes [target] if it is a directory, which the server only does when it is empty.
     *
     * @return whether there is a file at [target] that is still to be replaced
     */
    @Throws(IOException::class)
    private fun deleteTargetDirectory(target: FtpPath, targetFile: FTPFile?): Boolean {
        if (targetFile?.isDirectory == true) {
            try {
                Client.deleteDirectory(target)
            } catch (e: IOException) {
                throw e.toFileSystemExceptionForFtp(target.toString())
            }
            return false
        }
        return targetFile != null
    }

    /**
     * Renames [source] onto the existing [target]. Some servers refuse that, and then [target] is
     * moved aside first.
     *
     * A [NegativeReplyCodeException] means that the server refused and nothing happened. Any other
     * failure leaves the outcome unknown, so nothing is tried again.
     */
    @Throws(IOException::class)
    private fun replace(source: FtpPath, target: FtpPath) {
        try {
            Client.renameFile(source, target)
        } catch (e: NegativeReplyCodeException) {
            try {
                withTargetAside(target) { Client.renameFile(source, target) }
            } catch (e2: IOException) {
                e.addSuppressed(e2)
                throw e
            }
        }
    }

    /**
     * Moves the file at [target] aside, runs [action] to put something else there, and deletes the
     * file that was moved aside. It is put back if that did not work, see [putBack].
     */
    @Throws(IOException::class)
    private fun withTargetAside(target: FtpPath, action: () -> Unit) {
        val aside = target.resolveSibling(tempCopyFileName(target.fileNameByteString))
        moveAside(target, aside)
        try {
            action()
        } catch (e: IOException) {
            putBack(aside, target, e)
            throw e
        }
        try {
            Client.deleteFile(aside)
        } catch (e: IOException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in withTargetAside")
        }
    }

    @Throws(IOException::class)
    private fun moveAside(target: FtpPath, aside: FtpPath) {
        try {
            Client.renameFile(target, aside)
        } catch (e: NegativeReplyCodeException) {
            // Nothing was moved.
            throw e
        } catch (e: IOException) {
            putBack(aside, target, e)
            throw e
        }
    }

    /**
     * Renames [aside] back to [target] if the server refused what led to [failure], or else if it
     * says that there is nothing at [target]. Otherwise [aside] may be the only copy and stays.
     */
    private fun putBack(aside: FtpPath, target: FtpPath, failure: IOException) {
        try {
            if (failure is NegativeReplyCodeException || isMissing(target)) {
                Client.renameFile(aside, target)
            }
        } catch (e: IOException) {
            failure.addSuppressed(e)
        }
    }

    @Throws(IOException::class)
    private fun isMissing(path: FtpPath): Boolean =
        try {
            Client.listFile(path, true)
            false
        } catch (e: IOException) {
            if (e.toFileSystemExceptionForFtp(path.toString()) !is NoSuchFileException) {
                throw e
            }
            true
        }
}

private const val FAILURE_LOG_TAG = "FtpCopyMove"
