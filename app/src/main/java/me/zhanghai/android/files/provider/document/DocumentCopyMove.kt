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
import me.zhanghai.android.files.provider.common.tempCopyFileName
import me.zhanghai.android.files.provider.common.toByteString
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
        val transferToTarget = {
            try {
                transfer()
            } catch (e: ResolverException) {
                throw e.toIOException(source.toString(), target.toString())
            }
        }
        return if (DocumentResolver.exists(target)) {
            if (!copyOptions.replaceExisting) {
                throw FileAlreadyExistsException(target.toString())
            }
            // Removing the target must never remove the source.
            if (DocumentFileSystemProvider.isSameFile(source, target)) {
                throw FileSystemException(
                    source.toString(), target.toString(), "Source and target are the same file"
                )
            }
            replace(target, transferToTarget)
        } else {
            transferToTarget()
        }
    }

    /**
     * Replaces the existing [target]. The old document is renamed out of the way first, removed only
     * once [transfer] has succeeded, and renamed back if it fails.
     */
    @Throws(IOException::class)
    private fun replace(target: DocumentPath, transfer: () -> Uri): Uri {
        val backup = backUp(target)
        if (backup == null) {
            // Without renaming (e.g. MTP) the old document cannot be kept: the transfer always uses
            // the source or target name, so the old document has to make room first.
            try {
                DocumentResolver.remove(target)
            } catch (e: ResolverException) {
                throw e.toFileSystemException(target.toString())
            }
            return transfer()
        }
        return runCatching(transfer)
            .onSuccess { backup.remove() }
            .onFailure { backup.restore(it) }
            .getOrThrow()
    }

    /** Renames [target] to a temporary name, or returns null if it cannot be renamed. */
    @Throws(IOException::class)
    private fun backUp(target: DocumentPath): Backup? {
        val parent = target.parent ?: return null
        return try {
            val uri = DocumentResolver.getDocumentUri(target)
            if (DocumentResolver.isRenameSupported(uri)) {
                val parentUri = DocumentResolver.getDocumentUri(parent)
                val displayName = queryDisplayName(uri) ?: target.displayName!!
                val backupName = tempCopyFileName(target.displayName!!.toByteString()).toString()
                Backup(DocumentResolver.rename(target, backupName), parentUri, displayName)
            } else {
                null
            }
        } catch (e: ResolverException) {
            if (e.cause !is UnsupportedOperationException) {
                throw e.toIOException(target.toString())
            }
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? =
        try {
            DocumentResolver.getDisplayName(uri)
        } catch (e: ResolverException) {
            e.logFailure(FAILURE_LOG_TAG, "Cannot query the name of the old target")
            null
        }

    private fun ResolverException.toIOException(file: String, other: String? = null): IOException =
        cause as? InterruptedIOException ?: toFileSystemException(file, other)

    /** The old target under its temporary name. */
    private class Backup(
        private val uri: Uri,
        private val parentUri: Uri,
        private val displayName: String
    ) {
        fun remove() {
            try {
                DocumentResolver.remove(uri, parentUri)
            } catch (e: ResolverException) {
                e.logFailure(FAILURE_LOG_TAG, "Cannot remove the backup of the old target")
            }
        }

        /** Never removes the backup: it is the only copy of the old target. */
        fun restore(failure: Throwable) {
            try {
                DocumentResolver.rename(uri, displayName)
            } catch (e: ResolverException) {
                failure.addSuppressed(e)
            }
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
