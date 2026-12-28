/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp

import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.requireNotAtomicMove
import me.zhanghai.android.files.provider.common.Move
import me.zhanghai.android.files.provider.common.StreamCopy
import me.zhanghai.android.files.provider.common.checkExistingTarget
import me.zhanghai.android.files.provider.common.copyStreams
import me.zhanghai.android.files.provider.common.moveByRenameOrCopy
import me.zhanghai.android.files.provider.ftp.client.Client
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import me.zhanghai.android.files.util.logFailure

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
        if (targetFile != null) {
            try {
                Client.delete(target, targetFile.isDirectory)
            } catch (e: IOException) {
                throw e.toFileSystemExceptionForFtp(target.toString())
            }
        }
        when {
            sourceFile.isDirectory -> {
                try {
                    Client.createDirectory(target)
                } catch (e: IOException) {
                    throw e.toFileSystemExceptionForFtp(target.toString())
                }
                copyOptions.progressListener?.invoke(sourceSize)
            }
            sourceFile.isSymbolicLink ->
                throw UnsupportedOperationException("Cannot copy symbolic links")
            else -> {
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
                                Client.storeFile(target)
                            } catch (e: IOException) {
                                throw e.toFileSystemExceptionForFtp(target.toString())
                            }

                        override fun commit() {}

                        override fun discard() {
                            try {
                                Client.delete(target, sourceFile.isDirectory)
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
        if (!sourceFile.isSymbolicLink) {
            val timestamp = sourceFile.timestamp
            if (timestamp != null) {
                try {
                    Client.setLastModifiedTime(target, timestamp.toInstant())
                } catch (e: IOException) {
                    e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
                }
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
        if (targetFile != null) {
            try {
                Client.delete(target, targetFile.isDirectory)
            } catch (e: IOException) {
                throw e.toFileSystemExceptionForFtp(target.toString())
            }
        }
        moveByRenameOrCopy(
            object : Move {
                override fun rename(): Boolean {
                    try {
                        Client.renameFile(source, target)
                        return true
                    } catch (e: IOException) {
                        if (copyOptions.atomicMove) {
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
                        Client.listFile(source, true)
                        true
                    } catch (e: IOException) {
                        val exception = e.toFileSystemExceptionForFtp(source.toString())
                        if (exception !is NoSuchFileException) {
                            throw exception
                        }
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
            copyOptions, sourceSize
        )
    }
}

private const val FAILURE_LOG_TAG = "FtpCopyMove"
