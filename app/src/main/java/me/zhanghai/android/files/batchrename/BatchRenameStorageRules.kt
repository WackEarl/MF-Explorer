/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

/** Name rules of the storage a path is on, as far as they can be told from the path. */
object BatchRenameStorageRules {
    private val sharedStorageRoots = setOf("storage", "sdcard", "mnt")

    /** SMB, SAF and the emulated shared storage compare names without case. */
    fun isCaseInsensitive(
        isLinux: Boolean, isSmb: Boolean, isDocument: Boolean, path: String
    ): Boolean = isSmb || isDocument || (isLinux && isSharedStorage(path))

    /** FAT-like storages (shared storage, SAF) and SMB reject some characters. */
    fun hasRestrictedCharacters(
        isLinux: Boolean, isSmb: Boolean, isDocument: Boolean, path: String
    ): Boolean = isCaseInsensitive(isLinux, isSmb, isDocument, path)

    private fun isSharedStorage(path: String): Boolean =
        path.startsWith("/") && path.trimStart('/').substringBefore('/') in sharedStorageRoots
}
