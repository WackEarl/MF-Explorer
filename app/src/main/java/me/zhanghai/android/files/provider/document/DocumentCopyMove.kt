/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import android.net.Uri
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.requireNotAtomicMove
import me.zhanghai.android.files.provider.content.resolver.ResolverException
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver
import me.zhanghai.android.files.util.logFailure
import java.io.IOException
import java.io.InterruptedIOException

internal object DocumentCopyMove {
    @Throws(IOException::class)
    fun copy(source: DocumentPath, target: DocumentPath, copyOptions: CopyOptions): Uri {
        requireNotAtomicMove(copyOptions)
        return copyOrMove(source, target, copyOptions) {
            DocumentResolver.copy(
                source, target, copyOptions.progressIntervalMillis, copyOptions.progressListener
            )
        }
    }

    @Throws(IOException::class)
    fun move(source: DocumentPath, target: DocumentPath, copyOptions: CopyOptions): Uri =
        copyOrMove(source, target, copyOptions) {
            DocumentResolver.move(
                source, target, copyOptions.atomicMove, copyOptions.progressIntervalMillis,
                copyOptions.progressListener
            )
        }

    @Throws(IOException::class)
    private fun copyOrMove(
        source: DocumentPath,
        target: DocumentPath,
        copyOptions: CopyOptions,
        transfer: () -> Uri
    ): Uri {
        if (source == target) {
            val targetUri = try {
                DocumentResolver.getDocumentUri(target)
            } catch (e: ResolverException) {
                throw e.toFileSystemException(target.toString())
            }
            copyOptions.progressListener?.invokeWithSize(targetUri)
            return targetUri
        }
        // An atomic move gets here before FileJob could tell that two trees overlap.
        val targetParent = target.parent
        if (targetParent != null && DocumentFileSystemProvider.isInOtherTree(source, target)
            && DocumentFileSystemProvider.isInDocument(source, targetParent)) {
            throw FileSystemException(
                source.toString(), target.toString(), "Cannot copy or move into itself"
            )
        }
        if (DocumentResolver.exists(target)) {
            if (!copyOptions.replaceExisting) {
                throw FileAlreadyExistsException(target.toString())
            }
            // Removing the target must never remove the source.
            if (DocumentFileSystemProvider.isSameFile(source, target)) {
                throw FileSystemException(
                    source.toString(), target.toString(), "Source and target are the same file"
                )
            }
            try {
                DocumentResolver.remove(target)
            } catch (e: ResolverException) {
                throw e.toFileSystemException(target.toString())
            }
        }
        return try {
            transfer()
        } catch (e: ResolverException) {
            (e.cause as? InterruptedIOException)?.let { throw it }
            throw e.toFileSystemException(source.toString(), target.toString())
        }
    }

    private fun ((Long) -> Unit).invokeWithSize(uri: Uri) {
        val size = try {
            DocumentResolver.getSize(uri)
        } catch (e: ResolverException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in move")
            return
        } ?: return
        this(size)
    }
}

private const val FAILURE_LOG_TAG = "DocumentCopyMove"
