/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.IOException
import java.util.UUID
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.common.createDirectory
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAllBytes
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.util.logFailure

import org.json.JSONException
import org.json.JSONObject

/** An item in the trash of one storage. */
class TrashEntry(
    /** The folder in the trash that holds the item and its metadata. */
    val container: Path,
    /** The item itself. */
    val item: Path,
    val name: String,
    /** The original path relative to the storage root, or null when the metadata is lost. */
    val originalRelativePath: String?,
    /** When the item was deleted, in milliseconds since the epoch. */
    val deletedAtMillis: Long
)

/**
 * The trash of one storage: a hidden folder at the root of the storage or share. Each trashed
 * item gets its own folder that holds the item under its original name and a small JSON file
 * with the original path, relative to the storage root, and the deletion time. A missing or
 * broken JSON file loses only the metadata of that one item, which stays listed and can still
 * be deleted.
 */
class TrashStore(
    val storageRoot: Path,
    private val clock: () -> Long = System::currentTimeMillis
) {
    val trashDirectory: Path = TrashLocations.trashDirectory(storageRoot)

    sealed class MoveResult {
        class Moved(val entry: TrashEntry) : MoveResult()

        /** The item could not be moved into the trash; nothing was deleted. */
        class NotMoved(val cause: IOException) : MoveResult()
    }

    /**
     * Moves [path] into the trash with a rename on the same file system. Never copies and never
     * deletes: when the rename is not possible the item stays where it is.
     */
    fun moveToTrash(path: Path): MoveResult {
        val relative = relativePath(path)
            ?: return MoveResult.NotMoved(IOException("Not on this storage"))
        val name = path.fileName?.toString()
            ?: return MoveResult.NotMoved(IOException("No file name"))
        val container = try {
            trashDirectory.createDirectoriesIfMissing()
            var candidate: Path
            do {
                candidate = trashDirectory.resolve(UUID.randomUUID().toString())
            } while (candidate.exists(LinkOption.NOFOLLOW_LINKS))
            candidate.createDirectory()
            candidate
        } catch (e: IOException) {
            return MoveResult.NotMoved(e)
        }
        val target = container.resolve(name)
        try {
            path.moveTo(target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            deleteQuietly(container)
            return MoveResult.NotMoved(e)
        }
        val deletedAt = clock()
        try {
            writeMetadata(container, name, relative, deletedAt)
        } catch (e: IOException) {
            // The item is in the trash; only its original location is lost.
            e.logFailure(TAG, "Cannot write the trash metadata")
        }
        return MoveResult.Moved(TrashEntry(container, target, name, relative, deletedAt))
    }

    /** The items in the trash, newest first. Works without or with broken metadata. */
    fun list(): List<TrashEntry> {
        if (!trashDirectory.exists(LinkOption.NOFOLLOW_LINKS)) {
            return emptyList()
        }
        val containers = try {
            trashDirectory.newDirectoryStream().use { it.toList() }
        } catch (e: IOException) {
            e.logFailure(TAG, "Cannot list the trash")
            return emptyList()
        }
        return containers.mapNotNull { readEntry(it) }.sortedByDescending { it.deletedAtMillis }
    }

    private fun readEntry(container: Path): TrashEntry? {
        val children = try {
            if (!container.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    .isDirectory
            ) {
                return null
            }
            container.newDirectoryStream().use { it.toList() }
        } catch (e: IOException) {
            return null
        }
        val metadataFile = container.resolve(METADATA_FILE_NAME)
        val metadata = readMetadata(metadataFile)
        val item = children.firstOrNull { it.fileName.toString() != METADATA_FILE_NAME }
            ?: return null
        val name = item.fileName.toString()
        val modified = try {
            container.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .lastModifiedTime().toMillis()
        } catch (e: IOException) {
            0L
        }
        return TrashEntry(
            container, item, metadata?.first ?: name, metadata?.second,
            metadata?.third ?: modified
        )
    }

    private fun readMetadata(file: Path): Triple<String, String, Long>? =
        try {
            val json = JSONObject(String(file.readAllBytes(), Charsets.UTF_8))
            val original = json.getString(KEY_ORIGINAL_PATH)
            if (!isSafeRelativePath(original)) {
                null
            } else {
                Triple(json.optString(KEY_NAME, original.substringAfterLast('/')), original,
                    json.getLong(KEY_DELETED_AT))
            }
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        }

    private fun writeMetadata(container: Path, name: String, relative: String, deletedAt: Long) {
        val json = JSONObject()
            .put(KEY_VERSION, 1)
            .put(KEY_NAME, name)
            .put(KEY_ORIGINAL_PATH, relative)
            .put(KEY_DELETED_AT, deletedAt)
        container.resolve(METADATA_FILE_NAME).newOutputStream().use {
            it.write(json.toString().toByteArray(Charsets.UTF_8))
        }
    }

    sealed class RestoreTarget {
        class Ready(val target: Path) : RestoreTarget()

        /** The original location is unknown because the metadata is missing or broken. */
        object Unknown : RestoreTarget()
    }

    /**
     * Where [entry] is restored to. Missing parent folders are created again. The move itself is
     * done by the caller, so that a name conflict is handled like any other move conflict.
     */
    fun prepareRestore(entry: TrashEntry): RestoreTarget {
        val relative = entry.originalRelativePath ?: return RestoreTarget.Unknown
        var target = storageRoot
        for (segment in relative.split('/')) {
            target = target.resolve(segment)
        }
        val parent = target.parent
        if (parent != null && !parent.exists()) {
            parent.createDirectoriesIfMissing()
        }
        return RestoreTarget.Ready(target)
    }

    /** Removes the metadata and the folder of an entry whose item has been restored. */
    fun removeRestoredContainer(entry: TrashEntry) {
        try {
            entry.container.resolve(METADATA_FILE_NAME).deleteIfExistsQuietly()
            entry.container.delete()
        } catch (e: IOException) {
            e.logFailure(TAG, "Cannot remove the trash folder of a restored item")
        }
    }

    /** Deletes [entry] for good. */
    fun deletePermanently(entry: TrashEntry) {
        deleteRecursively(entry.container)
    }

    fun empty() {
        for (entry in list()) {
            try {
                deletePermanently(entry)
            } catch (e: IOException) {
                e.logFailure(TAG, "Cannot empty the trash")
            }
        }
    }

    /**
     * Deletes the items that have been in the trash for at least [days] days, judged by the stored
     * deletion time, so it also works when the app has not run for a long time. 0 keeps them.
     */
    fun autoEmpty(days: Int, now: Long = clock()): Int {
        if (days <= 0) {
            return 0
        }
        val maxAge = days.toLong() * DAY_MILLIS
        var deleted = 0
        for (entry in list()) {
            if (now - entry.deletedAtMillis >= maxAge) {
                try {
                    deletePermanently(entry)
                    deleted++
                } catch (e: IOException) {
                    e.logFailure(TAG, "Cannot auto-empty the trash")
                }
            }
        }
        return deleted
    }

    private fun relativePath(path: Path): String? {
        if (!path.startsWith(storageRoot) || path == storageRoot) {
            return null
        }
        return storageRoot.relativize(path).let { relative ->
            (0 until relative.nameCount).joinToString("/") { relative.getName(it).toString() }
        }
    }

    companion object {
        private const val TAG = "TrashStore"
        const val METADATA_FILE_NAME = ".trashinfo.json"
        private const val KEY_VERSION = "version"
        private const val KEY_NAME = "name"
        private const val KEY_ORIGINAL_PATH = "originalPath"
        private const val KEY_DELETED_AT = "deletedAt"
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000

        fun isSafeRelativePath(path: String): Boolean =
            path.isNotEmpty() && !path.startsWith('/') &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}

private fun deleteQuietly(path: Path) {
    try {
        path.delete()
    } catch (e: IOException) {
        // Ignored.
    }
}

private fun Path.deleteIfExistsQuietly() {
    try {
        java8.nio.file.Files.deleteIfExists(this)
    } catch (e: IOException) {
        // Ignored.
    }
}


/** Creates [this] and missing parents. Works without iterating the path names. */
@Throws(IOException::class)
internal fun Path.createDirectoriesIfMissing() {
    if (exists()) {
        return
    }
    parent?.createDirectoriesIfMissing()
    try {
        createDirectory()
    } catch (e: java8.nio.file.FileAlreadyExistsException) {
        // Created concurrently.
    }
}
