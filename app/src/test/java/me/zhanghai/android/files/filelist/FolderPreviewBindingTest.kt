/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.core.view.isVisible
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy
import java.text.Collator
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderPreviewBindingTest {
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

    private fun attrs(isDirectory: Boolean, epochSeconds: Long = 1_760_000_000L): BasicFileAttributes =
        object : BasicFileAttributes {
            override fun lastModifiedTime(): FileTime =
                FileTime.from(Instant.ofEpochSecond(epochSeconds))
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

    private fun createAdapterWithItem(
        viewType: FileViewType,
        item: FileItem,
        loader: FolderPreviewLoader,
        showPreview: Boolean = true
    ): Pair<FileListAdapter, FileListAdapter.ViewHolder> {
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined
        )
        adapter.viewType = viewType
        adapter.nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
        adapter.showFolderPreview = showPreview
        adapter.replaceListAndIsSearching(listOf(item), isSearching = true, searchDirectory = null)
        shadowOf(Looper.getMainLooper()).idle()

        val parent = FrameLayout(themedContext)
        val holder = adapter.onCreateViewHolder(parent, viewType.ordinal)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        return adapter to holder
    }

    @Test
    fun settingDefaultsToTrueAndToggles() {
        assertTrue(Settings.SHOW_FOLDER_PREVIEW.valueCompat)
        Settings.SHOW_FOLDER_PREVIEW.putValue(false)
        assertFalse(Settings.SHOW_FOLDER_PREVIEW.valueCompat)
        Settings.SHOW_FOLDER_PREVIEW.putValue(true)
        assertTrue(Settings.SHOW_FOLDER_PREVIEW.valueCompat)
    }

    @Test
    fun gridFolderWithPreviewShowsThumbnailWhenEnabledAndCountersWhenDisabled() {
        val dirPath = Paths.get("/tmp/mf-bind-preview")
        val imgPath = Paths.get("/tmp/mf-bind-preview/cover.jpg")
        val summary = FolderPreviewSummary(
            previewPath = imgPath,
            previewAttributes = attrs(isDirectory = false),
            fileCount = 12,
            subfolderCount = 3,
            fileCountComplete = true
        )
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { summary },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )

        val (_, enabledHolder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(dirPath),
            loader = loader,
            showPreview = true
        )
        assertTrue(enabledHolder.thumbnailImage.isVisible)
        assertTrue(enabledHolder.thumbnailOutlineView!!.isVisible)
        // The cover has not loaded yet: the info block stays until it has.
        assertTrue(enabledHolder.folderInfoLayout!!.isVisible)

        val (_, disabledHolder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(dirPath),
            loader = loader,
            showPreview = false
        )
        assertFalse(disabledHolder.thumbnailImage.isVisible)
        assertFalse(disabledHolder.directoryThumbnailImage!!.isVisible)
        assertTrue(disabledHolder.folderInfoLayout!!.isVisible)
        assertEquals("12", disabledHolder.folderFileCountText!!.text.toString())
        assertEquals("3", disabledHolder.folderSubfolderCountText!!.text.toString())
        assertTrue(disabledHolder.folderDateText!!.text.isNotEmpty())
    }

    @Test
    fun gridFolderWithoutMediaShowsCountersAndDate() {
        val dirPath = Paths.get("/tmp/mf-bind-nomedia")
        val summary = FolderPreviewSummary(
            previewPath = null,
            previewAttributes = null,
            fileCount = 1000,
            subfolderCount = 5,
            fileCountComplete = false,
            subfolderCountComplete = false
        )
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { summary },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )

        val (_, holder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(dirPath),
            loader = loader,
            showPreview = true
        )
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertFalse(holder.directoryThumbnailImage!!.isVisible)
        assertEquals("99+", holder.folderFileCountText!!.text.toString())
        assertEquals("5+", holder.folderSubfolderCountText!!.text.toString())
        assertTrue(holder.folderDateText!!.text.isNotEmpty())
    }

    @Test
    fun gridFolderErrorFallsBackToGenericFolderIcon() {
        val dirPath = Paths.get("/tmp/mf-bind-error")
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { throw IOException("No access") },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )

        val (_, holder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(dirPath),
            loader = loader,
            showPreview = true
        )
        assertTrue(holder.directoryThumbnailImage!!.isVisible)
        assertFalse(holder.folderInfoLayout!!.isVisible)
        assertFalse(holder.thumbnailImage.isVisible)
    }

    @Test
    fun recycleCancelsInFlightFolderPreviewJob() {
        val gate = CompletableDeferred<FolderPreviewSummary>()
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { gate.await() },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val (adapter, holder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(Paths.get("/tmp/mf-bind-cancel")),
            loader = loader,
            showPreview = true
        )
        val job = holder.folderPreviewJob
        assertTrue(job != null && job.isActive)
        adapter.onViewRecycled(holder)
        assertTrue(job!!.isCancelled)
    }

    @Test
    fun brokenCoverTriesNextCandidatesThenFallsBackToCounters() {
        val dirPath = Paths.get("/tmp/mf-bind-fallback")
        val c1 = Paths.get("/tmp/mf-bind-fallback/cover.jpg") to attrs(isDirectory = false)
        val c2 = Paths.get("/tmp/mf-bind-fallback/folder.png") to attrs(isDirectory = false)
        val c3 = Paths.get("/tmp/mf-bind-fallback/1.jpg") to attrs(isDirectory = false)
        val summary = FolderPreviewSummary(
            previewCandidates = listOf(c1, c2, c3),
            fileCount = 9,
            subfolderCount = 1,
            fileCountComplete = true
        )
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { summary },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )

        val attemptedOnSecondSuccess = mutableListOf<String>()
        val adapterSecondOk = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined,
            loadFolderPreviewImage = { _, data, onSuccess, onError ->
                attemptedOnSecondSuccess.add(data.first.name)
                if (data.first.name == "folder.png") onSuccess() else onError()
            }
        ).apply {
            viewType = FileViewType.GRID
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(listOf(folderItem(dirPath)), isSearching = true, searchDirectory = null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val holderOk = adapterSecondOk.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapterSecondOk.onBindViewHolder(holderOk, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("cover.jpg", "folder.png"), attemptedOnSecondSuccess)
        assertTrue(holderOk.thumbnailImage.isVisible)
        assertFalse(holderOk.folderInfoLayout!!.isVisible)
    }

    private fun gridHolderWithPendingCovers(
        candidateNames: List<String>,
        pending: MutableList<Pair<String, Pair<() -> Unit, () -> Unit>>>
    ): FileListAdapter.ViewHolder {
        val dirPath = Paths.get("/tmp/mf-bind-pending")
        val summary = FolderPreviewSummary(
            previewCandidates = candidateNames.map { dirPath.resolve(it) to attrs(isDirectory = false) },
            fileCount = 9,
            subfolderCount = 1,
            fileCountComplete = true
        )
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { summary },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined,
            loadFolderPreviewImage = { _, data, onSuccess, onError ->
                pending += data.first.name to (onSuccess to onError)
            }
        ).apply {
            viewType = FileViewType.GRID
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(listOf(folderItem(dirPath)), isSearching = true, searchDirectory = null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val holder = adapter.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        return holder
    }

    @Test
    fun infoBlockStaysVisibleWhileCoversLoadOrFailAndGoesOnSuccess() {
        val pending = mutableListOf<Pair<String, Pair<() -> Unit, () -> Unit>>>()
        val holder = gridHolderWithPendingCovers(listOf("b-01.mp3", "b-02.mp3", "b-03.mp3"), pending)

        // Candidate 1 is loading: counters and date show, not a blank tile.
        assertEquals(listOf("b-01.mp3"), pending.map { it.first })
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertFalse(holder.directoryThumbnailImage!!.isVisible)
        assertEquals("9", holder.folderFileCountText!!.text.toString())

        // Candidate 1 fails (no picture), candidate 2 is loading: still the info block.
        pending[0].second.second()
        assertEquals(listOf("b-01.mp3", "b-02.mp3"), pending.map { it.first })
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertTrue(holder.folderDateText!!.text.isNotEmpty())

        // Candidate 2 loads: the cover replaces the info block.
        pending[1].second.first()
        assertFalse(holder.folderInfoLayout!!.isVisible)
        assertTrue(holder.thumbnailImage.isVisible)
        assertFalse(holder.directoryThumbnailImage!!.isVisible)
    }

    @Test
    fun infoBlockStaysWhenTheLastCandidateFails() {
        val pending = mutableListOf<Pair<String, Pair<() -> Unit, () -> Unit>>>()
        val holder = gridHolderWithPendingCovers(listOf("b-01.mp3", "b-02.mp3"), pending)

        pending[0].second.second()
        assertTrue(holder.folderInfoLayout!!.isVisible)
        pending[1].second.second()

        assertEquals(2, pending.size)
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertFalse(holder.thumbnailImage.isVisible)
        assertEquals("9", holder.folderFileCountText!!.text.toString())
    }

    @Test
    fun allBrokenCandidatesFallBackToCounters() {
        val dirPath = Paths.get("/tmp/mf-bind-allfail")
        val summary = FolderPreviewSummary(
            previewCandidates = listOf(
                Paths.get("/tmp/mf-bind-allfail/cover.jpg") to attrs(isDirectory = false),
                Paths.get("/tmp/mf-bind-allfail/folder.png") to attrs(isDirectory = false),
                Paths.get("/tmp/mf-bind-allfail/1.jpg") to attrs(isDirectory = false)
            ),
            fileCount = 9,
            subfolderCount = 1,
            fileCountComplete = true
        )
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { summary },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val attemptedAllFail = mutableListOf<String>()
        val adapterAllFail = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined,
            loadFolderPreviewImage = { _, data, _, onError ->
                attemptedAllFail.add(data.first.name)
                onError()
            }
        ).apply {
            viewType = FileViewType.GRID
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(listOf(folderItem(dirPath)), isSearching = true, searchDirectory = null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val holderFail = adapterAllFail.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapterAllFail.onBindViewHolder(holderFail, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("cover.jpg", "folder.png", "1.jpg"), attemptedAllFail)
        assertFalse(holderFail.thumbnailImage.isVisible)
        assertTrue(holderFail.folderInfoLayout!!.isVisible)
        assertEquals("9", holderFail.folderFileCountText!!.text.toString())
        assertEquals("1", holderFail.folderSubfolderCountText!!.text.toString())
    }

    @Test
    fun setsAndClearsTalkBackContentDescriptionOnFolderTile() {
        val dirPath = Paths.get("/tmp/Vacation")
        val summary = FolderPreviewSummary(null, null, fileCount = 15, subfolderCount = 4)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { summary },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val (adapter, holder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(dirPath),
            loader = loader,
            showPreview = true
        )
        val desc = holder.itemLayout.contentDescription?.toString().orEmpty()
        assertTrue("Expected folder name in '$desc'", desc.contains("Vacation"))
        assertTrue("Expected file count in '$desc'", desc.contains("15"))
        assertTrue("Expected subfolder count in '$desc'", desc.contains("4"))

        adapter.onViewRecycled(holder)
        assertEquals(null, holder.itemLayout.contentDescription)
    }

    @Test
    fun missingLastModifiedHidesDateAndOmitsYearFromTalkBack() {
        val path = Paths.get("/tmp/NoMtimeFolder")
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { FolderPreviewSummary(null, null, 3, 1) },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val item = FileItem(
            path = path,
            nameCollationKey = Collator.getInstance().getCollationKey("NoMtimeFolder"),
            attributesNoFollowLinks = attrs(isDirectory = true, epochSeconds = 0L),
            symbolicLinkTarget = null,
            symbolicLinkTargetAttributes = null,
            isHidden = false,
            mimeType = MimeType.DIRECTORY
        )
        val (_, holder) = createAdapterWithItem(
            item = item,
            viewType = FileViewType.GRID,
            loader = loader,
            showPreview = false
        )
        assertFalse(holder.folderDateText!!.isVisible)
        assertFalse(holder.itemLayout.contentDescription.toString().contains("1970"))
    }

    @Test
    fun emptyFolderShowsEmptyLabelAndTalkBackDescription() {
        val path = Paths.get("/tmp/EmptyFolder")
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { FolderPreviewSummary(null, null, 0, 0) },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val (_, holder) = createAdapterWithItem(
            viewType = FileViewType.GRID,
            item = folderItem(path),
            loader = loader,
            showPreview = false
        )
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertFalse(holder.folderCountsLayout!!.isVisible)
        assertTrue(holder.folderEmptyText!!.isVisible)
        assertTrue(holder.itemLayout.contentDescription.toString().contains("EmptyFolder"))
    }

    @Test
    fun cancellingParentScopeCancelsInFlightFolderPreviewJob() {
        val parentScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val gate = CompletableDeferred<FolderPreviewSummary?>()
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { gate.await() },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val item = folderItem(Paths.get("/tmp/ScopeLeakFolder"))
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined,
            previewScope = parentScope
        )
        adapter.viewType = FileViewType.GRID
        adapter.nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
        adapter.showFolderPreview = true
        adapter.replaceListAndIsSearching(listOf(item), isSearching = true, searchDirectory = null)
        shadowOf(Looper.getMainLooper()).idle()

        val holder = adapter.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()

        val job = holder.folderPreviewJob
        assertNotNull(job)
        assertFalse(job!!.isCancelled)

        parentScope.cancel()
        assertTrue(job.isCancelled)
    }

    private fun fakeRemoteFolderPath(uri: String, name: String): Path = Proxy.newProxyInstance(
        Path::class.java.classLoader,
        arrayOf(Path::class.java)
    ) { _, method, args ->
        when (method.name) {
            "toUri" -> java.net.URI.create(uri)
            "toString" -> "/$name"
            "getFileName" -> Paths.get(name)
            "getFileSystem" -> Paths.get("/").fileSystem
            "hashCode" -> uri.hashCode()
            "equals" -> args?.firstOrNull()?.toString() == "/$name"
            else -> throw UnsupportedOperationException(method.name)
        }
    } as Path

    @Test
    fun disablingRemoteThumbnailsWithWarmCacheShowsGenericFolderAndSkipsImageLoad() {
        val readRemote = AtomicBoolean(true)
        val imageLoads = AtomicInteger(0)
        val coverPath = Paths.get("/tmp/RemoteAlbum/cover.jpg")
        val folderPath = fakeRemoteFolderPath("smb://nas/share/RemoteAlbum", "RemoteAlbum")
        assertTrue(folderPath.isRemotePath)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { FolderPreviewSummary(listOf(coverPath to attrs(isDirectory = false)), 5, 0) },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { readRemote.get() }
        )
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined,
            loadFolderPreviewImage = { _, _, onSuccess, _ ->
                imageLoads.incrementAndGet()
                onSuccess()
            }
        ).apply {
            viewType = FileViewType.GRID
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(listOf(folderItem(folderPath)), isSearching = true, searchDirectory = null)
        }
        shadowOf(Looper.getMainLooper()).idle()

        val holder = adapter.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, imageLoads.get())

        readRemote.set(false)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, imageLoads.get())
        assertTrue(holder.directoryThumbnailImage!!.isVisible)
        assertFalse(holder.folderInfoLayout!!.isVisible)
    }

    @Test
    fun delayedScanAndDelayedImageCallbackAfterRebindAreIgnored() {
        val folderA = Paths.get("/tmp/FolderA")
        val folderB = Paths.get("/tmp/FolderB")
        val coverA = Paths.get("/tmp/FolderA/cover.jpg")
        var pendingOnSuccess: (() -> Unit)? = null
        var pendingOnError: (() -> Unit)? = null
        val imageLoads = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { path ->
                if (path == folderA) {
                    FolderPreviewSummary(listOf(coverA to attrs(isDirectory = false)), 10, 1)
                } else {
                    FolderPreviewSummary(null, null, 2, 3)
                }
            },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loader,
            mainDispatcher = Dispatchers.Unconfined,
            loadFolderPreviewImage = { _, _, onSuccess, onError ->
                imageLoads.incrementAndGet()
                pendingOnSuccess = onSuccess
                pendingOnError = onError
            }
        ).apply {
            viewType = FileViewType.GRID
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(
                listOf(folderItem(folderA), folderItem(folderB)), isSearching = true, searchDirectory = null
            )
        }
        shadowOf(Looper.getMainLooper()).idle()

        val holder = adapter.onCreateViewHolder(FrameLayout(themedContext), FileViewType.GRID.ordinal)
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, imageLoads.get())

        adapter.onViewRecycled(holder)
        adapter.onBindViewHolder(holder, 1, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertEquals("2", holder.folderFileCountText!!.text.toString())

        pendingOnSuccess!!.invoke()
        pendingOnError!!.invoke()
        assertEquals(1, imageLoads.get())
        assertTrue(holder.folderInfoLayout!!.isVisible)
        assertEquals("2", holder.folderFileCountText!!.text.toString())
        assertEquals("3", holder.folderSubfolderCountText!!.text.toString())
    }
}
