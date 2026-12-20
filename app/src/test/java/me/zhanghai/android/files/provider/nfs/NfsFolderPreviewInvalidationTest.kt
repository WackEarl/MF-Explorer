/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs

import me.zhanghai.android.files.filelist.FolderPreviewCache
import me.zhanghai.android.files.filelist.FolderPreviewCacheKey
import me.zhanghai.android.files.filelist.FolderPreviewSummary
import me.zhanghai.android.files.provider.nfs.client.Authority
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Robolectric because the export travels in the URI query, built with android.net.Uri.
@RunWith(RobolectricTestRunner::class)
class NfsFolderPreviewInvalidationTest {
    private val fileSystem = NfsFileSystemProvider.getOrNewFileSystem(
        Authority("10.0.2.2", Authority.PORTMAPPER, "/export", 1000, 1000)
    )

    @After
    fun closeFileSystem() {
        fileSystem.close()
    }

    @Test
    fun refreshOfAnNfsFolderDropsItsChildrensPreviews() {
        val cache = FolderPreviewCache()
        val parent = fileSystem.getPath("/media")
        val child = fileSystem.getPath("/media/rc3-150")
        val other = fileSystem.getPath("/mediathek/rc3-150")
        cache.put(FolderPreviewCacheKey.of(child, 1L), FolderPreviewSummary(null, null, 100, 0, false, false))
        cache.put(FolderPreviewCacheKey.of(other, 1L), FolderPreviewSummary(null, null, 1, 0))

        cache.invalidateDirectoryAndChildren(parent)

        assertNull(cache.get(FolderPreviewCacheKey.of(child, 1L)))
        assertNotNull(cache.get(FolderPreviewCacheKey.of(other, 1L)))
    }
}
