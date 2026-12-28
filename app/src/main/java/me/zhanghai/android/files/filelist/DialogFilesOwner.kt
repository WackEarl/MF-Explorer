/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/**
 * Holds the files of open dialogs, so that the dialogs only need to save a key: thousands of files
 * do not fit into the saved instance state.
 */
interface DialogFilesOwner {
    /** Keeps a copy of [files] and returns the key to it. */
    fun putDialogFiles(files: FileItemSet): String

    /** Returns null if the process has died since the files were put. */
    fun getDialogFiles(key: String): FileItemSet?

    fun releaseDialogFiles(key: String)
}
