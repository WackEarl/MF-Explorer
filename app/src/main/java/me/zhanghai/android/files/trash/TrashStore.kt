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
import me.zhanghai.android.files.provider.common.OmittedEntries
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
            TrashRoots.remember(storageRoot)
            candidate
        } catch (e: IOException) {
            return MoveResult.NotMoved(e)
        }
        // The item lives in its own subfolder, so its name can never collide with the metadata
        // file next to it (for example an item that is itself named .trashinfo.json).
        val target = container.resolve(ITEM_DIRECTORY_NAME).resolve(name)
        val deletedAt = clock()
        // The metadata is written before the move, so an item in the trash always has its
        // original location, even if the process ends right after the move.
        try {
            container.resolve(ITEM_DIRECTORY_NAME).createDirectory()
            writeMetadata(container, name, relative, deletedAt)
        } catch (e: IOException) {
            deleteTreeQuietly(container)
            return MoveResult.NotMoved(e)
        }
        try {
            path.moveTo(target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            deleteTreeQuietly(container)
            return MoveResult.NotMoved(e)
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
        val entries = mutableListOf<TrashEntry>()
        for (container in containers) {
            val entry = readEntry(container)
            if (entry != null) {
                entries += entry
            } else {
                removeIfStaleLeftover(container)
            }
        }
        return entries.sortedByDescending { it.deletedAtMillis }
    }

    /**
     * Removes a container that holds no item and has not changed for [LEFTOVER_MIN_AGE_MILLIS].
     * Such a container was left behind when the process ended between writing the metadata and
     * moving the item, or after restoring the item and before removing its container. A move that
     * is still running is never that old, so it cannot lose its container.
     */
    private fun removeIfStaleLeftover(container: Path) {
        try {
            val attributes = container.readAttributes(
                BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
            )
            if (!attributes.isDirectory) {
                return
            }
            if (clock() - attributes.lastModifiedTime().toMillis() < LEFTOVER_MIN_AGE_MILLIS) {
                return
            }
            val children = container.newDirectoryStream().use { it.toList() }
            for (child in children) {
                val name = child.fileName.toString()
                if (name == METADATA_FILE_NAME) {
                    continue
                }
                if (name == ITEM_DIRECTORY_NAME &&
                    child.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                        .isDirectory &&
                    child.isEmptyDirectory()
                ) {
                    continue
                }
                // Something else is in the container; keep it.
                return
            }
            deleteTree(container)
        } catch (e: IOException) {
            e.logFailure(TAG, "Cannot remove an empty trash folder")
        }
    }

    private fun readEntry(container: Path): TrashEntry? {
        try {
            if (!container.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    .isDirectory
            ) {
                return null
            }
        } catch (e: IOException) {
            return null
        }
        val metadataFile = container.resolve(METADATA_FILE_NAME)
        val metadata = readMetadata(metadataFile)
        // A container without the item was left behind when the process ended between writing
        // the metadata and moving the item, or the item was restored.
        val item = findItem(container, metadata) ?: return null
        val name = item.fileName.toString()
        val modified = try {
            container.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .lastModifiedTime().toMillis()
        } catch (e: IOException) {
            0L
        }
        return TrashEntry(
            container, item, metadata?.name ?: name, metadata?.originalRelativePath,
            metadata?.deletedAtMillis ?: modified
        )
    }

    /**
     * The item of [container]. It is in the `item` subfolder. Containers written by older builds
     * of this feature kept the item directly in the container; they are read as well, so their
     * items stay visible and can be restored or deleted.
     */
    private fun findItem(container: Path, metadata: Metadata?): Path? {
        val children = try {
            container.newDirectoryStream().use { it.toList() }
        } catch (e: IOException) {
            return null
        }
        val itemDirectory = children.firstOrNull { it.fileName.toString() == ITEM_DIRECTORY_NAME }
        val others = children.filter {
            val name = it.fileName.toString()
            name != METADATA_FILE_NAME && name != ITEM_DIRECTORY_NAME
        }
        if (metadata?.layout == LAYOUT_ITEM_DIRECTORY) {
            // Written with the item in its own subfolder.
            return if (itemDirectory != null && others.isEmpty()) {
                childrenOf(itemDirectory).firstOrNull()
            } else {
                null
            }
        }
        // Without the layout marker the container was written by an older build of this
        // feature, or its metadata is lost.
        if (itemDirectory != null && others.isEmpty() && isDirectory(itemDirectory)) {
            val inside = childrenOf(itemDirectory)
            if (inside.isEmpty()) {
                // An old empty folder named "item" lies directly in the container and is the
                // item itself. Otherwise the empty subfolder was left behind before the item
                // was moved in, or after it was restored.
                return if (metadata?.name == ITEM_DIRECTORY_NAME) itemDirectory else null
            }
            val item = inside.singleOrNull()
            // The subfolder of a new container holds exactly the item, under its original name.
            // Builds that introduced the subfolder wrote no marker, so an unmarked container
            // can still be new. Without metadata a single child is taken as that item.
            // An old folder named "item" whose only child is named "item" looks exactly like an
            // unmarked new container whose item is named "item". With metadata that names
            // "item", the folder is read as the old item; without metadata it is read from the
            // subfolder.
            val oldFolderNamedItem = metadata?.name == ITEM_DIRECTORY_NAME &&
                item?.fileName?.toString() == ITEM_DIRECTORY_NAME
            if (item != null && !oldFolderNamedItem &&
                (metadata == null || item.fileName.toString() == metadata.name)
            ) {
                return item
            }
            // Otherwise the directory "item" is an old item itself: an old folder named "item",
            // also one that holds a child named "item". A new subfolder never holds more than
            // the one item, and holds it under the name stored in the metadata.
            return itemDirectory
        }
        // Old layout: the item lies directly in the container.
        return (others + listOfNotNull(itemDirectory)).firstOrNull()
    }

    private fun childrenOf(directory: Path): List<Path> =
        try {
            directory.newDirectoryStream().use { it.toList() }
        } catch (e: IOException) {
            emptyList()
        }

    private fun isDirectory(path: Path): Boolean =
        try {
            path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                .isDirectory
        } catch (e: IOException) {
            false
        }

    private class Metadata(
        val name: String,
        val originalRelativePath: String,
        val deletedAtMillis: Long,
        /** [LAYOUT_ITEM_DIRECTORY] when the item is in its own subfolder, 0 when not marked. */
        val layout: Int
    )

    private fun readMetadata(file: Path): Metadata? =
        try {
            val json = JSONObject(String(file.readAllBytes(), Charsets.UTF_8))
            val original = json.getString(KEY_ORIGINAL_PATH)
            if (!isSafeRelativePath(original)) {
                null
            } else {
                Metadata(
                    json.optString(KEY_NAME, original.substringAfterLast('/')), original,
                    json.getLong(KEY_DELETED_AT), json.optInt(KEY_LAYOUT, 0)
                )
            }
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        }

    private fun writeMetadata(container: Path, name: String, relative: String, deletedAt: Long) {
        val json = JSONObject()
            .put(KEY_VERSION, 1)
            .put(KEY_LAYOUT, LAYOUT_ITEM_DIRECTORY)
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
        val segments = relative.split('/')
        var parent = storageRoot
        // Only the parent folders are checked: a symbolic link at the target itself is a name
        // conflict and is handled by the caller without following it.
        for (segment in segments.dropLast(1)) {
            parent = parent.resolve(segment)
            if (parent.exists(LinkOption.NOFOLLOW_LINKS)) {
                val attributes = parent.readAttributes(
                    BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
                )
                if (attributes.isSymbolicLink) {
                    // Following it could restore the item outside this storage.
                    throw IOException("A folder on the way to the original location is a symbolic link")
                }
                if (!attributes.isDirectory) {
                    throw IOException("A folder on the way to the original location is a file")
                }
            } else {
                parent.createDirectory()
            }
        }
        return RestoreTarget.Ready(parent.resolve(segments.last()))
    }

    /** Removes the metadata and the folder of an entry whose item is gone: restored or deleted. */
    fun removeRestoredContainer(entry: TrashEntry) {
        try {
            entry.container.resolve(METADATA_FILE_NAME).deleteIfExistsQuietly()
            entry.container.resolve(ITEM_DIRECTORY_NAME).deleteIfExistsQuietly()
            entry.container.delete()
        } catch (e: IOException) {
            e.logFailure(TAG, "Cannot remove the trash folder of a restored item")
        }
    }

    /** Deletes [entry] for good. */
    fun deletePermanently(entry: TrashEntry) {
        deleteTree(entry.container)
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

        /** The subfolder of a container that holds the item under its original name. */
        const val ITEM_DIRECTORY_NAME = "item"
        private const val KEY_VERSION = "version"
        private const val KEY_NAME = "name"
        private const val KEY_ORIGINAL_PATH = "originalPath"
        private const val KEY_DELETED_AT = "deletedAt"
        private const val KEY_LAYOUT = "layout"

        /** The layout written by [KEY_LAYOUT]: the item is in the "item" subfolder. */
        private const val LAYOUT_ITEM_DIRECTORY = 2
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000

        /** How long an empty container is kept before listing removes it. */
        private const val LEFTOVER_MIN_AGE_MILLIS = DAY_MILLIS

        fun isSafeRelativePath(path: String): Boolean =
            path.isNotEmpty() && !path.startsWith('/') &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}

/** Whether a listing of this directory has no entries and left none out. */
@Throws(IOException::class)
internal fun Path.isEmptyDirectory(): Boolean =
    newDirectoryStream().use { it.toList() }.isEmpty() && this !in OmittedEntries

/** Removes a container that was not filled, with the item subfolder and metadata in it. */
@Throws(IOException::class)
private fun deleteTree(path: Path) {
    java8.nio.file.Files.walkFileTree(path, object : java8.nio.file.SimpleFileVisitor<Path>() {
        override fun visitFile(
            file: Path,
            attrs: BasicFileAttributes
        ): java8.nio.file.FileVisitResult {
            file.delete()
            return java8.nio.file.FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(
            dir: Path,
            exc: IOException?
        ): java8.nio.file.FileVisitResult {
            if (exc != null) {
                throw exc
            }
            dir.delete()
            return java8.nio.file.FileVisitResult.CONTINUE
        }
    })
}

private fun deleteTreeQuietly(path: Path) {
    try {
        java8.nio.file.Files.walkFileTree(path, object : java8.nio.file.SimpleFileVisitor<Path>() {
            override fun visitFile(
                file: Path,
                attrs: BasicFileAttributes
            ): java8.nio.file.FileVisitResult {
                file.delete()
                return java8.nio.file.FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(
                dir: Path,
                exc: IOException?
            ): java8.nio.file.FileVisitResult {
                dir.delete()
                return java8.nio.file.FileVisitResult.CONTINUE
            }
        })
    } catch (e: IOException) {
        // Ignored.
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
