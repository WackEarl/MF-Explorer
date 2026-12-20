/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.os.Looper
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData

/**
 * Whether the audio player has a queue, playing or paused. The service sets it and the file list
 * shows its "Now playing" action while it is true, which is why it is held outside of the service:
 * the list must not have to start the service, or connect to it, to find out.
 */
object AudioSessionState {
    private val mutableActive = MutableLiveData(false)

    val active: LiveData<Boolean> get() = mutableActive

    val isActive: Boolean get() = mutableActive.value == true

    /**
     * Callable from any thread. On the main thread, where the service calls it, the value is set
     * at once: the observers hear of it in the same turn of the looper, and nothing depends on a
     * handler that outlives the looper it was made for.
     */
    fun setActive(active: Boolean) {
        if (Looper.getMainLooper().isCurrentThread) {
            mutableActive.value = active
        } else {
            mutableActive.postValue(active)
        }
    }

    /** Set at once, for the main thread: tests. */
    internal fun setActiveNow(active: Boolean) {
        mutableActive.value = active
    }
}
