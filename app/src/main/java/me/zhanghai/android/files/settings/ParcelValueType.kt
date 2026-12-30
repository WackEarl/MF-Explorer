/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.os.Parcel
import java8.nio.file.Path
import me.zhanghai.android.files.app.appClassLoader
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.filelist.OpenTabs
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.navigation.StandardDirectorySettings
import me.zhanghai.android.files.util.asBase64
import me.zhanghai.android.files.util.toByteArray
import me.zhanghai.android.files.util.use

/**
 * The type of a setting that is stored as a Base64 Parcel. A Parcel says itself what it contains,
 * so the value read from it is checked before it is used.
 */
class ParcelValueType<T> private constructor(private val accepts: (Any?) -> Boolean) {
    /** @throws Exception if [stored] cannot be read or is not a value of this type. */
    fun decode(stored: String): T {
        val bytes = stored.asBase64().toByteArray()
        val value = Parcel.obtain().use { parcel ->
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            parcel.readValue(appClassLoader)
        }
        require(accepts(value)) { "The stored value has another type" }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    companion object {
        val PATH = ParcelValueType<Path> { it is Path }
        val OPEN_TABS = ParcelValueType<OpenTabs?> { value ->
            value is OpenTabs && isListOf<Path>(value.paths)
        }
        val FILE_SORT_OPTIONS = ParcelValueType<FileSortOptions> { it is FileSortOptions }
        val STANDARD_DIRECTORY_SETTINGS = ParcelValueType<List<StandardDirectorySettings>> {
            isListOf<StandardDirectorySettings>(it)
        }
        val BOOKMARK_DIRECTORIES = ParcelValueType<List<BookmarkDirectory>> {
            isListOf<BookmarkDirectory>(it)
        }

        private inline fun <reified E> isListOf(value: Any?): Boolean =
            value is List<*> && value.all { it is E }
    }
}
