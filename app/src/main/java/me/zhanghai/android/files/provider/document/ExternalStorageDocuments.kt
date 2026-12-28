/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import android.provider.DocumentsContract
import java8.nio.file.Path
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.pathFileCompat
import me.zhanghai.android.files.compat.uuidCompat
import me.zhanghai.android.files.provider.common.ProviderHooks
import me.zhanghai.android.files.provider.linux.LinuxPath
import java.io.File
import java.io.IOException

/*
 * A local path and a document of the system's storage provider can name the same file. Only the
 * paths are compared here, no provider is queried, and the shared storage ignores case.
 */

/** Whether one local path and one document path name the same place, else false. */
internal fun isSameLocation(path: Path, path2: Path): Boolean {
    val (file, file2) = toLocalFiles(path, path2) ?: return false
    return file.path.equals(file2.path, ignoreCase = true)
}

/**
 * Whether [path] is [directory] or lies inside it, for one local path and one document path, else
 * false.
 */
internal fun isInLocation(directory: Path, path: Path): Boolean {
    val (directoryFile, file) = toLocalFiles(directory, path) ?: return false
    return generateSequence(file) { it.parentFile }
        .any { it.path.equals(directoryFile.path, ignoreCase = true) }
}

private fun toLocalFiles(path: Path, path2: Path): Pair<File, File>? {
    val isMixed = (path is LinuxPath && path2 is DocumentPath)
        || (path is DocumentPath && path2 is LinuxPath)
    if (!isMixed) {
        return null
    }
    val file = path.toLocalFile() ?: return null
    val file2 = path2.toLocalFile() ?: return null
    return file.resolved() to file2.resolved()
}

private fun Path.toLocalFile(): File? =
    when (this) {
        is LinuxPath -> toFile()
        is DocumentPath -> toExternalStorageFile()
        else -> null
    }

/** The file behind a document of the storage provider, or null when it cannot be told. */
private fun DocumentPath.toExternalStorageFile(): File? {
    if (treeUri.authority != DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY) {
        return null
    }
    val treeDocumentId = DocumentsContract.getTreeDocumentId(treeUri)
    if (':' !in treeDocumentId) {
        return null
    }
    val rootDirectory = findRootDirectory(treeDocumentId.substringBefore(':')) ?: return null
    // The display names of this provider are the file names.
    return File(File(rootDirectory, treeDocumentId.substringAfter(':')), toString())
}

private fun findRootDirectory(rootId: String): File? {
    val volumes = ProviderHooks.storageVolumes()
    return when (rootId) {
        DocumentsContractCompat.EXTERNAL_STORAGE_PRIMARY_EMULATED_ROOT_ID ->
            volumes.find { it.isPrimaryCompat }?.pathFileCompat
        ROOT_ID_HOME ->
            volumes.find { it.isPrimaryCompat }?.let { File(it.pathFileCompat, "Documents") }
        else -> volumes.find { rootId.equals(it.uuidCompat, ignoreCase = true) }?.pathFileCompat
    }
}

/** Without symbolic links such as `/sdcard`, as far as that can be told. */
private fun File.resolved(): File =
    try {
        canonicalFile
    } catch (e: IOException) {
        absoluteFile
    }

private const val ROOT_ID_HOME = "home"
