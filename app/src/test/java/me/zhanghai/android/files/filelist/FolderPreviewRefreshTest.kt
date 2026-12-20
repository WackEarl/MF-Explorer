/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.text.Collator
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pull-to-refresh must reload folder previews even when the folder's mtime is unchanged, e.g.
 * after a file inside a subfolder was overwritten or a previous scan failed. DiffUtil compares
 * [FileItem]s by value, so a plain list reload does not rebind such tiles.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderPreviewRefreshTest {
    private lateinit var themedContext: Context

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, app)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        themedContext = ContextThemeWrapper(app, R.style.Theme_MaterialFiles_Material3)
        Settings.SHOW_FOLDER_PREVIEW.putValue(true)
    }

    private fun stubListener(): FileListAdapter.Listener = Proxy.newProxyInstance(
        FileListAdapter.Listener::class.java.classLoader,
        arrayOf(FileListAdapter.Listener::class.java)
    ) { _, _, _ -> Unit } as FileListAdapter.Listener

    private fun attrs(isDirectory: Boolean): BasicFileAttributes =
        object : BasicFileAttributes {
            override fun lastModifiedTime(): FileTime =
                FileTime.from(Instant.ofEpochSecond(1_760_000_000L))
            override fun lastAccessTime(): FileTime = FileTime.fromMillis(0)
            override fun creationTime(): FileTime = FileTime.fromMillis(0)
            override fun isRegularFile(): Boolean = !isDirectory
            override fun isDirectory(): Boolean = isDirectory
            override fun isSymbolicLink(): Boolean = false
            override fun isOther(): Boolean = false
            override fun size(): Long = 0L
            override fun fileKey(): Any? = null
        }

    private fun folderItem(path: Path): FileItem = FileItem(
        path = path,
        nameCollationKey = Collator.getInstance().getCollationKey(path.name),
        attributesNoFollowLinks = attrs(isDirectory = true),
        symbolicLinkTarget = null,
        symbolicLinkTargetAttributes = null,
        isHidden = false,
        mimeType = MimeType.DIRECTORY
    )

    private fun summary(fileCount: Int) = FolderPreviewSummary(
        previewPath = null,
        previewAttributes = null,
        fileCount = fileCount,
        subfolderCount = 0,
        fileCountComplete = true
    )

    private class ChangeCounter : RecyclerView.AdapterDataObserver() {
        val changes = AtomicInteger()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
            changes.incrementAndGet()
        }
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            changes.incrementAndGet()
        }
    }

    @Test
    fun reloadWithUnchangedFolderMtimeRebindsAndRescansPreview() {
        val parentPath = Paths.get("/tmp/mf-refresh")
        val dirPath = Paths.get("/tmp/mf-refresh/album")
        val scans = AtomicInteger()
        val cache = FolderPreviewCache()
        val loader = FolderPreviewLoader(
            cache = cache,
            scanner = { summary(scans.incrementAndGet()) },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined
        )
        adapter.viewType = FileViewType.GRID
        adapter.nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
        adapter.showFolderPreview = true
        val item = folderItem(dirPath)
        adapter.replaceListAndIsSearching(listOf(item), isSearching = true, searchDirectory = null)
        shadowOf(Looper.getMainLooper()).idle()
        val holder = adapter.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, scans.get())
        assertEquals("1", holder.folderFileCountText!!.text.toString())

        val counter = ChangeCounter()
        adapter.registerAdapterDataObserver(counter)
        // Same FileItem (same mtime) comes back from the reload.
        adapter.reloadFolderPreviews(parentPath)
        adapter.replaceListAndIsSearching(listOf(item), isSearching = true, searchDirectory = null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, counter.changes.get())

        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, scans.get())
        assertEquals("2", holder.folderFileCountText!!.text.toString())
    }

    @Test
    fun reloadRebindsEvenWhenNothingWasCachedForExampleAfterAFailedScan() {
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { null },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined
        )
        adapter.viewType = FileViewType.GRID
        adapter.nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
        adapter.showFolderPreview = true
        adapter.replaceListAndIsSearching(
            listOf(folderItem(Paths.get("/tmp/mf-refresh-failed/a"))),
            isSearching = true,
            searchDirectory = null
        )
        shadowOf(Looper.getMainLooper()).idle()
        val counter = ChangeCounter()
        adapter.registerAdapterDataObserver(counter)
        adapter.reloadFolderPreviews(Paths.get("/tmp/mf-refresh-failed"))
        assertEquals(1, counter.changes.get())
    }

    @Test
    fun cacheInvalidationBumpsGenerationOnlyWhenEntriesWereRemoved() {
        val cache = FolderPreviewCache()
        val dir = Paths.get("/tmp/mf-gen/a")
        assertEquals(0L, cache.invalidations.value)
        cache.invalidateAffected(listOf(dir))
        assertEquals(0L, cache.invalidations.value)
        cache.put(FolderPreviewCacheKey.of(dir, 1L, false), summary(1))
        cache.invalidateAffected(listOf(Paths.get("/tmp/mf-gen/a/b.jpg")))
        assertEquals(1L, cache.invalidations.value)
        cache.put(FolderPreviewCacheKey.of(dir, 1L, false), summary(1))
        cache.invalidateDirectoryAndChildren(Paths.get("/tmp/mf-gen"))
        assertEquals(2L, cache.invalidations.value)
        cache.put(FolderPreviewCacheKey.of(dir, 1L, false), summary(1))
        cache.invalidate(dir)
        assertEquals(3L, cache.invalidations.value)
    }
}
