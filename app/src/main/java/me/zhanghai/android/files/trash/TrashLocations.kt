/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.content.Context
import android.os.Build
import android.os.Environment
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.compat.getDescriptionCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.pathCompat
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.TrashPathDefaults
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DeviceStorage
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.util.isMounted
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.valueCompat

/** Where the trash of a storage lives and which storage a path belongs to. */
object TrashLocations {
    const val DIRECTORY_NAME = TrashPathDefaults.DIRECTORY_NAME

    fun trashDirectory(storageRoot: Path): Path = storageRoot.resolve(DIRECTORY_NAME)

    /**
     * Whether [root] is on the local file system. Only local roots are emptied automatically when
     * the app starts; a network root is emptied when its trash is opened, because reaching it can
     * block for a long time.
     */
    fun isLocalRoot(root: Path): Boolean = root.isLinuxPath

    /**
     * Whether [name] is the name of the trash folder. The comparison ignores case, because on a
     * case-insensitive volume such as a FAT or exFAT SD card another spelling names the same
     * folder. On a case-sensitive volume a folder with another spelling is treated as the trash
     * as well, which only hides a folder with this very unusual name.
     */
    fun isTrashDirectoryName(name: String?): Boolean = name.equals(DIRECTORY_NAME, ignoreCase = true)

    /**
     * Whether [path] is a trash folder or lies inside one. Only a folder named like the trash
     * directly in the root of a storage or share counts; a folder of that name elsewhere belongs
     * to the user and is treated like any other folder.
     */
    fun isInTrash(path: Path, localRoots: List<Path>? = null): Boolean {
        if (!path.isAbsolute) {
            return false
        }
        for (index in 0 until path.nameCount) {
            if (!isTrashDirectoryName(path.getName(index).toString())) {
                continue
            }
            val candidate = path.prefix(index + 1)
            val parent = candidate.parent ?: continue
            val root = storageRootIgnoringTrash(parent, localRoots)
            if (root != null && root == parent) {
                return true
            }
        }
        return false
    }

    /** Whether [path] is the trash folder of the storage listed in [directory]. */
    fun isTrashDirectory(path: Path): Boolean =
        isTrashDirectoryName(path.fileName?.toString()) && isInTrash(path)

    private fun Path.prefix(nameCount: Int): Path {
        var result = root ?: this
        for (index in 0 until nameCount) {
            result = result.resolve(getName(index).toString())
        }
        return result
    }

    /**
     * The root of the storage or share that holds [path], where its trash folder goes. Null when
     * the path cannot have a trash, for example inside an archive or when it already is in one.
     */
    fun storageRootOf(path: Path, localRoots: List<Path>? = null): Path? {
        if (isInTrash(path, localRoots)) {
            return null
        }
        return storageRootIgnoringTrash(path, localRoots)
    }

    private fun storageRootIgnoringTrash(path: Path, localRoots: List<Path>?): Path? {
        if (!path.isAbsolute || path.isArchivePath) {
            return null
        }
        if (path.isLinuxPath) {
            return (localRoots ?: localStorageRoots())
                .filter { path.startsWith(it) }
                .maxByOrNull { it.nameCount }
                ?: path.root
        }
        if (path.isSmbPath) {
            // An SMB file system lists the shares of the server; the share is the first segment.
            return if (path.nameCount >= 1) path.root?.resolve(path.getName(0)) else null
        }
        return path.root
    }

    /** The roots of the local volumes: the root file system, the primary storage, SD cards. */
    fun localStorageRoots(): List<Path> {
        val roots = LinkedHashSet<Path>()
        roots.add(Paths.get("/"))
        roots.add(Paths.get(Environment.getExternalStorageDirectory().path))
        for (storage in Settings.STORAGES.valueCompat) {
            if (storage is DeviceStorage) {
                roots.add(storage.path)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            for (volume in StorageVolumeListLiveData.valueCompat) {
                if (volume.isMounted) {
                    roots.add(Paths.get(volume.pathCompat))
                }
            }
        }
        return roots.toList()
    }

    /** A storage whose trash can be shown in the trash view. */
    class TrashStorage(val name: String, val root: Path)

    /** The storages of the navigation drawer that have a path, each with its trash root. */
    fun trashStorages(context: Context): List<TrashStorage> {
        val storages = mutableListOf<TrashStorage>()
        fun add(name: String, path: Path) {
            val root = storageRootOf(path) ?: return
            if (storages.none { it.root == root }) {
                storages += TrashStorage(name, root)
            }
        }
        for (storage in Settings.STORAGES.valueCompat) {
            storage.path?.let { add(storage.getName(context), it) }
        }
        if (Environment::class.supportsExternalStorageManager() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
        ) {
            for (volume in StorageVolumeListLiveData.valueCompat) {
                if (!volume.isPrimaryCompat && volume.isMounted) {
                    add(volume.getDescriptionCompat(context), Paths.get(volume.pathCompat))
                }
            }
        }
        return storages
    }
}
