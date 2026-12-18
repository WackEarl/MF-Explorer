/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.net.URI
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences

/**
 * The storage roots on which something was moved to the trash. The automatic emptying at app
 * start uses them to also empty the trash of storages that are not in the settings or the
 * navigation drawer, for example a share that was only opened by its path.
 */
object TrashRoots {
    private const val KEY_TRASH_ROOTS = "trash_known_roots"

    /** Most roots are kept; the oldest remembered ones are dropped beyond this. */
    private const val MAX_ROOTS = 100

    @Synchronized
    fun remember(root: Path) {
        val uri = try {
            root.toUri().toString()
        } catch (e: Exception) {
            return
        }
        val preferences = defaultSharedPreferences
        val roots = preferences.getStringSet(KEY_TRASH_ROOTS, emptySet()).orEmpty()
        if (uri in roots) {
            return
        }
        val updated = (roots + uri).let { if (it.size > MAX_ROOTS) it.drop(it.size - MAX_ROOTS) else it }
        preferences.edit().putStringSet(KEY_TRASH_ROOTS, updated.toSet()).apply()
    }

    fun remembered(): List<Path> =
        defaultSharedPreferences.getStringSet(KEY_TRASH_ROOTS, emptySet()).orEmpty()
            .mapNotNull { uri ->
                try {
                    Paths.get(URI.create(uri))
                } catch (e: Exception) {
                    null
                }
            }
}
