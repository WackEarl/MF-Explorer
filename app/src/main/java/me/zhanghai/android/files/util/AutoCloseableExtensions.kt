/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

fun AutoCloseable.closeSafe() {
    try {
        close()
    } catch (e: Exception) {
        e.logFailure(FAILURE_LOG_TAG, "Failure in closeSafe")
    }
}

private const val FAILURE_LOG_TAG = "AutoCloseableExtensions"
