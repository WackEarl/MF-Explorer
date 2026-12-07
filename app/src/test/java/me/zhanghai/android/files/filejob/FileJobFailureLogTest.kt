/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream

/** Issue #287: a failed file job is logged without the path from its exception. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileJobFailureLogTest {
    private val originalErr = System.err
    private val err = ByteArrayOutputStream()

    @Before
    fun setUp() {
        ShadowLog.clear()
        // FileJobService reads system services through the app-wide application, which
        // AppProvider sets at startup together with initializers this test does not need.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        System.setErr(PrintStream(err, true))
    }

    @After
    fun tearDown() {
        System.setErr(originalErr)
    }

    @Test
    fun aFailedJobDoesNotLeakThePath() {
        val service = Robolectric.buildService(FileJobService::class.java).create().get()
        val job = object : FileJob() {
            override fun run() {
                throw IOException("Cannot copy /storage/emulated/0/DCIM/holiday-01.jpg")
            }
        }

        job.runOn(service)

        val errText = err.toString()
        assertFalse(errText, "holiday-01.jpg" in errText)
        val logs = ShadowLog.getLogs().filter { it.tag == "FileJob" }
        assertEquals(1, logs.size)
        val logged = "${logs[0].msg} ${logs[0].throwable}"
        assertFalse(logged, "holiday-01.jpg" in logged)
        assertTrue(logged, "IOException" in logged)
    }
}
