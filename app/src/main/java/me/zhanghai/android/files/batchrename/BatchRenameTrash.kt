/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

/** Keeps batch rename away from the trash folder and its content. */
object BatchRenameTrash {
    const val DIRECTORY_NAME = ".mfexplorer-trash"

    /**
     * Whether a path with these name [segments] is the trash folder or lies inside one. Checked by
     * name so that it also works before the trash is merged; a user folder of that name elsewhere
     * is excluded as well, which only hides batch rename there.
     */
    fun isTrashRelated(segments: List<String>): Boolean = DIRECTORY_NAME in segments
}
