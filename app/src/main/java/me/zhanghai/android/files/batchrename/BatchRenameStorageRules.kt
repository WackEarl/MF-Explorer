/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

/** What the storage of one or more folders does with names. */
data class BatchRenameStorage(
    val isCaseInsensitive: Boolean,
    val hasRestrictedCharacters: Boolean
)

/** Name rules of the storage a path is on. */
object BatchRenameStorageRules {
    private val sharedStorageRoots = setOf("storage", "sdcard", "mnt")

    /** File systems that compare names without case and reject the FAT character set. */
    private val fatLikeTypes = setOf(
        "vfat", "msdos", "fat", "exfat", "sdfat", "texfat", "ntfs", "ntfs3", "fuseblk", "cifs",
        "smb3", "smbfs"
    )

    /** File systems that compare names with case and allow any character but '/' and NUL. */
    private val caseSensitiveTypes = setOf(
        "ext2", "ext3", "ext4", "f2fs", "xfs", "btrfs", "jfs", "reiserfs", "erofs", "tmpfs",
        "nfs", "nfs4"
    )

    /**
     * SMB, SAF and the emulated shared storage compare names without case.
     *
     * For a Linux path the type of the mounted file system ([fileSystemType], e.g. from
     * FileStore.type()) is the better signal: a FAT-formatted USB stick below /mnt is recognised,
     * and an ext4 volume below /storage is not treated as FAT. Types that say nothing about the
     * names, such as "fuse" (the emulated shared storage) or "sdcardfs", and a type that could not
     * be read fall back to the path: below /storage, /sdcard or /mnt the storage counts as
     * case-insensitive, which is the conservative choice there (duplicates that differ only in case
     * are reported instead of silently colliding).
     */
    fun isCaseInsensitive(
        isLinux: Boolean, isSmb: Boolean, isDocument: Boolean, path: String,
        fileSystemType: String? = null
    ): Boolean = isSmb || isDocument || (isLinux && isLinuxCaseInsensitive(path, fileSystemType))

    /** FAT-like storages (shared storage, SAF) and SMB reject some characters. */
    fun hasRestrictedCharacters(
        isLinux: Boolean, isSmb: Boolean, isDocument: Boolean, path: String,
        fileSystemType: String? = null
    ): Boolean = isCaseInsensitive(isLinux, isSmb, isDocument, path, fileSystemType)

    /**
     * The rules of all folders of [paths] taken together. The folder counts, as the new name is
     * created there; [check] is asked once per distinct folder.
     */
    fun <P : Any> ofFolders(
        paths: List<P>,
        parentOf: (P) -> P?,
        check: (P) -> BatchRenameStorage
    ): BatchRenameStorage {
        val storages = paths.mapTo(LinkedHashSet()) { parentOf(it) ?: it }.map(check)
        return BatchRenameStorage(
            storages.any { it.isCaseInsensitive },
            storages.any { it.hasRestrictedCharacters }
        )
    }

    private fun isLinuxCaseInsensitive(path: String, fileSystemType: String?): Boolean {
        val type = fileSystemType?.lowercase()?.substringBefore('.')
        return when (type) {
            in fatLikeTypes -> true
            in caseSensitiveTypes -> false
            else -> isSharedStorage(path)
        }
    }

    private fun isSharedStorage(path: String): Boolean =
        path.startsWith("/") && path.trimStart('/').substringBefore('/') in sharedStorageRoots
}
