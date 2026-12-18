/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.remote

import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService

/**
 * Architecture review B-3: every RemoteFileSystemProviderInterface got its own cached thread pool,
 * and a new interface is created for every call to getRemoteFileSystemProviderInterface().
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteFileSystemProviderInterfaceExecutorTest {
    private fun executorOf(remoteInterface: RemoteFileSystemProviderInterface): ExecutorService =
        RemoteFileSystemProviderInterface::class.java.getDeclaredField("executorService")
            .apply { isAccessible = true }
            .get(remoteInterface) as ExecutorService

    @Test
    fun allInterfacesShareOneExecutor() {
        val first = RemoteFileSystemProviderInterface(LinuxFileSystemProvider)
        val second = RemoteFileSystemProviderInterface(LinuxFileSystemProvider)

        assertSame(executorOf(first), executorOf(second))
    }
}
