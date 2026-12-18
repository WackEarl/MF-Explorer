/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.os.Looper
import java8.nio.file.Path
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Architecture review T-3: reusable test harness for running [FileJob] subclasses against
 * in-memory [TestFileSystem] instances without touching real storage or native libraries.
 */
internal class FileJobTestHarness {
    val service: FileJobService

    init {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        service = Robolectric.buildService(FileJobService::class.java).create().get()
    }

    fun newFileSystem(scheme: String = "test"): TestFileSystem = TestFileSystem(scheme)

    fun run(job: FileJob) {
        job.runOn(service)
        shadowOf(Looper.getMainLooper()).idle()
    }

    fun assertExists(fs: TestFileSystem, path: String) {
        assertTrue("expected path to exist: $path", fs.exists(path))
    }

    fun assertMissing(fs: TestFileSystem, path: String) {
        assertFalse("expected path not to exist: $path", fs.exists(path))
    }

    fun assertText(fs: TestFileSystem, path: String, expected: String) {
        assertExists(fs, path)
        assertEquals(expected, fs.content(path))
    }

    fun path(fs: TestFileSystem, path: String): Path = fs.path(path)
}
