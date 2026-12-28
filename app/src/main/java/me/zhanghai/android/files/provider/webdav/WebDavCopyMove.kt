/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import at.bitfire.dav4jvm.exception.DavException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.requireNotAtomicMove
import me.zhanghai.android.files.provider.common.Move
import me.zhanghai.android.files.provider.common.StreamCopy
import me.zhanghai.android.files.provider.common.checkExistingTarget
import me.zhanghai.android.files.provider.common.copyStreams
import me.zhanghai.android.files.provider.common.moveByRenameOrCopy
import me.zhanghai.android.files.provider.common.tempCopyFileName
import me.zhanghai.android.files.provider.webdav.client.Client
import me.zhanghai.android.files.provider.webdav.client.isDirectory
import me.zhanghai.android.files.provider.webdav.client.isSymbolicLink
import me.zhanghai.android.files.provider.webdav.client.lastModifiedTime
import me.zhanghai.android.files.provider.webdav.client.size
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import me.zhanghai.android.files.util.logFailure

internal object WebDavCopyMove {
    @Throws(IOException::class)
    fun copy(source: WebDavPath, target: WebDavPath, copyOptions: CopyOptions) {
        requireNotAtomicMove(copyOptions)
        val sourceResponse = try {
            Client.findProperties(source, copyOptions.noFollowLinks)
        } catch (e: DavException) {
            throw e.toFileSystemException(source.toString())
        }
        val targetFile = try {
            Client.findPropertiesOrNull(target, true)
        } catch (e: DavException) {
            throw e.toFileSystemException(target.toString())
        }
        val sourceSize = sourceResponse.size
        if (checkExistingTarget(source, target, targetFile != null, sourceSize, copyOptions)) {
            return
        }
        when {
            sourceResponse.isDirectory -> {
                if (targetFile != null && !targetFile.isDirectory) {
                    val backup = target.tempCopy()
                    try {
                        Client.move(target, backup)
                    } catch (e: DavException) {
                        throw e.toFileSystemException(target.toString())
                    }
                    try {
                        Client.makeCollection(target)
                        try {
                            Client.delete(backup)
                        } catch (e: DavException) {
                            e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
                        }
                    } catch (e: DavException) {
                        try {
                            Client.move(backup, target, overwrite = true)
                        } catch (e2: DavException) {
                            e.addSuppressed(e2)
                        }
                        throw e.toFileSystemException(target.toString())
                    }
                } else {
                    try {
                        Client.makeCollection(target)
                    } catch (e: DavException) {
                        val exception = e.toFileSystemException(target.toString())
                        if (targetFile?.isDirectory != true
                            || exception !is FileAlreadyExistsException) {
                            throw exception
                        }
                    }
                }
                copyOptions.progressListener?.invoke(sourceSize)
            }
            sourceResponse.isSymbolicLink ->
                throw UnsupportedOperationException("Cannot copy symbolic links")
            else -> {
                val writePath = if (targetFile != null) target.tempCopy() else target
                copyStreams(
                    object : StreamCopy {
                        override fun openSource(): InputStream =
                            try {
                                Client.get(source)
                            } catch (e: DavException) {
                                throw e.toFileSystemException(source.toString())
                            }

                        override fun openTarget(): OutputStream =
                            try {
                                Client.put(writePath)
                            } catch (e: DavException) {
                                throw e.toFileSystemException(writePath.toString())
                            }

                        override fun commit() {
                            if (writePath != target) {
                                try {
                                    Client.move(writePath, target, overwrite = true)
                                } catch (e: DavException) {
                                    throw e.toFileSystemException(target.toString())
                                }
                            }
                        }

                        override fun discard() {
                            try {
                                Client.delete(writePath)
                            } catch (e: DavException) {
                                e.logFailure(FAILURE_LOG_TAG, "Failure in discard")
                            }
                        }
                    },
                    copyOptions
                )
            }
        }
        // We don't take error when copying attribute fatal, so errors will only be logged from now
        // on.
        if (!sourceResponse.isSymbolicLink) {
            val lastModifiedTime = sourceResponse.lastModifiedTime
            if (lastModifiedTime != null) {
                try {
                    Client.setLastModifiedTime(target, lastModifiedTime)
                } catch (e: DavException) {
                    e.logFailure(FAILURE_LOG_TAG, "Failure in copy")
                }
            }
        }
    }

    @Throws(IOException::class)
    fun move(source: WebDavPath, target: WebDavPath, copyOptions: CopyOptions) {
        val sourceResponse = try {
            Client.findProperties(source, copyOptions.noFollowLinks)
        } catch (e: DavException) {
            throw e.toFileSystemException(source.toString())
        }
        val targetResponse = try {
            Client.findPropertiesOrNull(target, true)
        } catch (e: DavException) {
            throw e.toFileSystemException(target.toString())
        }
        val sourceSize = sourceResponse.size
        if (checkExistingTarget(source, target, targetResponse != null, sourceSize, copyOptions)) {
            return
        }
        moveByRenameOrCopy(
            object : Move {
                override fun rename(): Boolean {
                    try {
                        Client.move(
                            source, target,
                            overwrite = targetResponse != null,
                            sourceIsDirectory = sourceResponse.isDirectory
                        )
                        return true
                    } catch (e: DavException) {
                        if (copyOptions.atomicMove) {
                            throw e.toFileSystemException(source.toString(), target.toString())
                        }
                        return false
                    }
                }

                override fun copy(copyOptions: CopyOptions) {
                    WebDavCopyMove.copy(source, target, copyOptions)
                }

                override fun deleteSource() {
                    try {
                        Client.delete(source, sourceResponse.isDirectory)
                    } catch (e: DavException) {
                        throw e.toFileSystemException(source.toString())
                    }
                }

                override fun sourceExists(): Boolean =
                    try {
                        Client.findPropertiesOrNull(source, true) != null
                    } catch (e: DavException) {
                        val exception = e.toFileSystemException(source.toString())
                        if (exception !is NoSuchFileException) {
                            throw exception
                        }
                        false
                    }

                override fun deleteTarget() {
                    // Replacing a directory with a directory merged into it, so there is nothing to
                    // roll back.
                    if (sourceResponse.isDirectory && targetResponse?.isDirectory == true) {
                        return
                    }
                    try {
                        Client.delete(target, sourceResponse.isDirectory)
                    } catch (e: DavException) {
                        throw e.toFileSystemException(target.toString())
                    }
                }
            },
            copyOptions, sourceSize
        )
    }

    private fun WebDavPath.tempCopy(): WebDavPath =
        resolveSibling(tempCopyFileName(fileNameByteString))
}

private const val FAILURE_LOG_TAG = "WebDavCopyMove"
