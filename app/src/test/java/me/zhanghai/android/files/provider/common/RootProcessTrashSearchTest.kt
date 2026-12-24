/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #512: the search runs in the root and Shizuku helper process, which has no application and
 * keeps the default hooks. Recognising the trash there must not read the settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RootProcessTrashSearchTest {
    @Before
    fun setUp() {
        // The helper process never sets the application.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, null)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    // A Linux path: the folder walk itself cannot run here (the Linux provider is native), but
    // the start of the search already asks whether the folder is in the trash.
    @Test
    fun aSearchStartedInsideTheTrashFindsNothingWithoutTheSettings() {
        val trash = Paths.get("/storage/emulated/0/.mfexplorer-trash/id1")
        val results = mutableListOf<Path>()

        WalkFileTreeSearchable.search(trash, "report", 0) { results.addAll(it) }

        assertTrue(results.isEmpty())
    }
}
