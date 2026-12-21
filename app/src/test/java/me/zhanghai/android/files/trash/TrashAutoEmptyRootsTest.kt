/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java8.nio.file.Paths
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Review #217, B-4 (b): only local roots are emptied automatically when the app starts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashAutoEmptyRootsTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    @Test
    fun aLocalStorageRootIsEmptiedAtStart() {
        assertTrue(TrashLocations.isLocalRoot(Paths.get("/storage/emulated/0")))
        assertTrue(TrashLocations.isLocalRoot(Paths.get("/")))
    }

    @Test
    fun aRootOfAnotherFileSystemIsLeftForTheTrashView() {
        assertFalse(TrashLocations.isLocalRoot(TestFileSystem("test").path("/")))
    }
}
