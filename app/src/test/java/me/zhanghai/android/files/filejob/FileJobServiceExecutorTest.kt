/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ExecutorService

/** Architecture review B-3: FileJobService never shut its executor down. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileJobServiceExecutorTest {
    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
    }

    private fun executorOf(service: FileJobService): ExecutorService =
        FileJobService::class.java.getDeclaredField("executorService")
            .apply { isAccessible = true }
            .get(service) as ExecutorService

    @Test
    fun destroyingTheServiceShutsItsExecutorDown() {
        val controller = Robolectric.buildService(FileJobService::class.java).create()
        val executor = executorOf(controller.get())
        assertFalse(executor.isShutdown)

        controller.destroy()

        assertTrue("the executor of the destroyed service is still running", executor.isShutdown)
    }
}
