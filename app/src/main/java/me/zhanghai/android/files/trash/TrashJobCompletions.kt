/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.os.Handler
import android.os.Looper

/**
 * Tells the trash view when a restore or delete job in the trash has ended, so it reloads when
 * the job is done instead of after a fixed delay.
 */
object TrashJobCompletions {
    private val listeners = mutableSetOf<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Called on the job thread when a job in the trash has ended. */
    fun onFinished() {
        mainHandler.post {
            listeners.toList().forEach { it() }
        }
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }
}
