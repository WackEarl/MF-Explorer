/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.content.Context
import android.net.ConnectivityManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NfsNetworkMonitorTest {
    @Test
    fun registeringTwiceKeepsOneSetOfCallbacks() {
        val context = RuntimeEnvironment.getApplication()
        val shadow =
            shadowOf(context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
        NfsNetworkMonitor.register(context)
        val afterFirst = shadow.networkCallbacks.size
        NfsNetworkMonitor.register(context)
        assertEquals(afterFirst, shadow.networkCallbacks.size)
    }
}
