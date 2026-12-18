/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.reflect.Proxy
import java.text.Collator
import java.time.Instant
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
            truncated = false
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
        assertFalse(enabledHolder.folderInfoLayout!!.isVisible)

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
            truncated = true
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
        assertEquals("999+", holder.folderFileCountText!!.text.toString())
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
            truncated = false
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
            truncated = false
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
        val summary = FolderPreviewSummary(null, null, fileCount = 15, subfolderCount = 4, truncated = false)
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
    fun listViewDoesNotScanFolders() {
        val scans = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                scans.incrementAndGet()
                FolderPreviewSummary(null, null, 1, 0, false)
            },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        createAdapterWithItem(
            viewType = FileViewType.LIST,
            item = folderItem(Paths.get("/tmp/mf-bind-list")),
            loader = loader,
            showPreview = true
        )
        assertEquals(0, scans.get())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun renderGridPreviewShotsWhenRequested() {
        val outDirPath = System.getenv("MF_RENDER_FOLDER_PREVIEW_SHOTS") ?: return
        val outDir = File(outDirPath).apply { mkdirs() }
        renderThemeShot(outDir, "grid_light.png", nightMode = false, bgColor = Color.parseColor("#FDFBFF"))
        renderThemeShot(outDir, "grid_dark.png", nightMode = true, bgColor = Color.parseColor("#1B1B1F"))
    }

    private fun samplePreviewLoader(): FolderPreviewLoader = FolderPreviewLoader(
        cache = FolderPreviewCache(),
        scanner = { p ->
            when (p.name) {
                "Vacation" -> FolderPreviewSummary(
                    Paths.get("/tmp/Vacation/cover.jpg"), attrs(isDirectory = false), 42, 2, false
                )
                "Documents" -> FolderPreviewSummary(null, null, 128, 6, false)
                else -> throw IOException("denied")
            }
        },
        ioDispatcher = Dispatchers.Unconfined,
        readRemoteFilesForThumbnail = { true }
    )

    private fun renderThemeShot(outDir: File, fileName: String, nightMode: Boolean, bgColor: Int) {
        val app = RuntimeEnvironment.getApplication()
        val config = Configuration(app.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                if (nightMode) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val ctx = ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_MaterialFiles_Material3)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(bgColor)
            setPadding(16, 16, 16, 16)
        }
        val items = listOf(
            folderItem(Paths.get("/tmp/Vacation")),
            folderItem(Paths.get("/tmp/Documents")),
            folderItem(Paths.get("/tmp/Restricted"))
        )
        val adapter = FileListAdapter(stubListener(), samplePreviewLoader(), Dispatchers.Unconfined).apply {
            viewType = FileViewType.GRID
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(items, isSearching = true, searchDirectory = null)
        }
        shadowOf(Looper.getMainLooper()).idle()
        for (i in items.indices) {
            val holder = adapter.onCreateViewHolder(row, FileViewType.GRID.ordinal)
            adapter.onBindViewHolder(holder, i, emptyList())
            shadowOf(Looper.getMainLooper()).idle()
            if (i == 0) {
                holder.directoryThumbnailImage?.isVisible = false
                holder.thumbnailImage.setImageDrawable(
                    GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        intArrayOf(Color.parseColor("#2E7D9B"), Color.parseColor("#66BB6A"))
                    )
                )
            }
            val lp = LinearLayout.LayoutParams(280, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = 12
            }
            row.addView(holder.itemView, lp)
        }
        val widthSpec = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(widthSpec, heightSpec)
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        val bitmap = Bitmap.createBitmap(row.measuredWidth, row.measuredHeight, Bitmap.Config.ARGB_8888)
        row.draw(Canvas(bitmap))
        FileOutputStream(File(outDir, fileName)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
