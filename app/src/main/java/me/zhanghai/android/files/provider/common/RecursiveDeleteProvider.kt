/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

/** Implemented by a file system provider whose delete may remove a directory with its content. */
interface RecursiveDeleteProvider {
    val deletesRecursively: Boolean
}
