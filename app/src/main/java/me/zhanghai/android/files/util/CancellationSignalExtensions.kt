/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.os.CancellationSignal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible

// @see androidx.room.CoroutinesRoom.execute
/**
 * Runs [block] on the IO dispatcher with a [CancellationSignal] that is cancelled, together with
 * the thread running [block], when the calling coroutine is cancelled. The work is a child of the
 * caller, so it cannot outlive it.
 */
suspend fun <T> runWithCancellationSignal(block: (CancellationSignal) -> T): T = coroutineScope {
    val signal = CancellationSignal()
    val deferred = async(Dispatchers.IO) {
        runInterruptible { block(signal) }
    }
    deferred.invokeOnCompletion { cause ->
        if (cause != null) {
            signal.cancel()
        }
    }
    deferred.await()
}
