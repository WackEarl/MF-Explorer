/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import me.zhanghai.android.files.provider.linux.isLinuxPath

/**
 * Recognises the trash folder by the structure of a path alone, without the settings or any
 * Android API, so that it also works in the helper process of root and Shizuku. This is the
 * default of [ProviderHooks.isInTrash]; the app replaces it with the check over all storages.
 */
object TrashPathDefaults {
    /** The name of the trash folder in the root of a storage. */
    const val DIRECTORY_NAME = ".mfexplorer-trash"

    /** Whether [name] names the trash folder, ignoring case (FAT and exFAT volumes). */
    fun isDirectoryName(name: String?): Boolean = name.equals(DIRECTORY_NAME, ignoreCase = true)

    /**
     * Whether [path] is a trash folder or lies inside one. A folder named like the trash counts
     * only directly in a storage root: for a Linux path `/`, a child of `/storage` or a child of
     * `/storage/emulated`; for any other path the root of the path.
     */
    fun isInTrash(path: Path): Boolean {
        if (!path.isAbsolute) {
            return false
        }
        val names = (0 until path.nameCount).map { path.getName(it).toString() }
        return names.indices.any { index ->
            isDirectoryName(names[index]) && isStorageRoot(path, names.subList(0, index))
        }
    }

    private fun isStorageRoot(path: Path, parentNames: List<String>): Boolean =
        if (path.isLinuxPath) {
            when (parentNames.size) {
                0 -> true
                2 -> parentNames[0] == "storage"
                3 -> parentNames[0] == "storage" && parentNames[1] == "emulated"
                else -> false
            }
        } else {
            parentNames.isEmpty()
        }
}
