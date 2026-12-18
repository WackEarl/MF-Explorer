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
    const val DIRECTORY_NAME = ".mfexplorer-trash"

    fun trashDirectory(storageRoot: Path): Path = storageRoot.resolve(DIRECTORY_NAME)

    fun isTrashDirectoryName(name: String?): Boolean = name == DIRECTORY_NAME

    /** Whether [path] is a trash folder or lies inside one. */
    fun isInTrash(path: Path): Boolean =
        (0 until path.nameCount).any { isTrashDirectoryName(path.getName(it).toString()) }

    /**
     * The root of the storage or share that holds [path], where its trash folder goes. Null when
     * the path cannot have a trash, for example inside an archive or when it already is in one.
     */
    fun storageRootOf(path: Path, localRoots: List<Path> = localStorageRoots()): Path? {
        if (!path.isAbsolute || path.isArchivePath || isInTrash(path)) {
            return null
        }
        if (path.isLinuxPath) {
            return localRoots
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
