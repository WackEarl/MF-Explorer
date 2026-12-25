/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.os.Looper
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.core.view.isVisible
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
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
import java.lang.reflect.Proxy
import java.text.Collator
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderPreviewListBindingTest {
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

    private val dateText: String
        get() = Instant.ofEpochSecond(1_760_000_000L).formatShort(themedContext)

    private val separator: String
        get() = themedContext.getString(R.string.file_item_description_separator)

    private class Images {
        val loads = AtomicInteger(0)
        var failing = emptySet<Path>()
        val pendingSuccess = mutableListOf<() -> Unit>()
        var deferSuccess = false
        val loader: FolderPreviewImageLoader = { _, data, onSuccess, onError ->
            loads.incrementAndGet()
            when {
                data.first in failing -> onError()
                deferSuccess -> pendingSuccess += onSuccess
                else -> onSuccess()
            }
        }
    }

    private fun loaderOf(
        scans: AtomicInteger = AtomicInteger(0),
        readRemote: () -> Boolean = { true },
        summaryOf: (Path) -> FolderPreviewSummary
    ) = FolderPreviewLoader(
        cache = FolderPreviewCache(),
        scanner = { path -> scans.incrementAndGet(); summaryOf(path) },
        ioDispatcher = Dispatchers.Unconfined,
        readRemoteFilesForThumbnail = readRemote
    )

    private fun adapterOf(
        items: List<FileItem>,
        loader: FolderPreviewLoader,
        images: Images = Images(),
        showPreview: Boolean = true
    ): FileListAdapter = FileListAdapter(
        listener = stubListener(),
        folderPreviewLoader = loader,
        mainDispatcher = Dispatchers.Unconfined,
        loadFolderPreviewImage = images.loader
    ).apply {
        viewType = FileViewType.LIST
        nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
        showFolderPreview = showPreview
        replaceListAndIsSearching(items, isSearching = true, searchDirectory = null)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun FileListAdapter.bindNew(position: Int = 0): FileListAdapter.ViewHolder {
        val holder = onCreateViewHolder(FrameLayout(themedContext), viewType.ordinal)
        onBindViewHolder(holder, position, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        return holder
    }

    private fun cover(dir: Path) = dir.resolve("cover.jpg") to attrs(isDirectory = false)

    private fun iconSpans(holder: FileListAdapter.ViewHolder): Int {
        val text = holder.descriptionText!!.text as? Spanned ?: return 0
        return text.getSpans(0, text.length, ImageSpan::class.java).size
    }

    private fun counts(files: String, folders: String?): String {
        val p = FOLDER_COUNT_ICON_PLACEHOLDER
        val fileCounts = "$p\u00A0$files"
        return if (folders == null) fileCounts else "$fileCounts\u2002$p\u00A0$folders"
    }

    @Test
    fun folderWithCoverShowsThumbnailBadgeAndIconCountsAfterDate() {
        val dir = Paths.get("/tmp/mf-list/Photos")
        val images = Images()
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf { FolderPreviewSummary(listOf(cover(it)), 12, 3) },
            images
        )
        val holder = adapter.bindNew()
        assertEquals(1, images.loads.get())
        assertTrue(holder.thumbnailImage.isVisible)
        assertFalse(holder.iconImage.isVisible)
        assertTrue(holder.folderBadgeImage!!.isVisible)
        assertEquals(dateText + separator + counts("12", "3"), holder.descriptionText!!.text.toString())
        assertEquals(2, iconSpans(holder))
        assertEquals(
            "Photos, 12 files, 3 folders, $dateText",
            holder.itemLayout.contentDescription.toString()
        )
    }

    @Test
    fun countIconsAreTintedWithTheInfoLineColorAtTextHeight() {
        val dir = Paths.get("/tmp/mf-list/Tinted")
        val adapter = adapterOf(listOf(folderItem(dir)), loaderOf { FolderPreviewSummary(null, null, 2, 1) })
        val holder = adapter.bindNew()
        val text = holder.descriptionText!!.text as Spanned
        val size = holder.descriptionText!!.textSize.toInt()
        for (span in text.getSpans(0, text.length, ImageSpan::class.java)) {
            val bounds = span.drawable.bounds
            assertTrue(kotlin.math.abs(bounds.height() - size) <= 1)
            assertEquals(bounds.width(), bounds.height())
        }
    }

    @Test
    fun zeroCountsAreOmittedAndSingularIsUsed() {
        val dir = Paths.get("/tmp/mf-list/One")
        val adapter = adapterOf(listOf(folderItem(dir)), loaderOf { FolderPreviewSummary(null, null, 1, 0) })
        val holder = adapter.bindNew()
        assertEquals(dateText + separator + counts("1", null), holder.descriptionText!!.text.toString())
        assertEquals(1, iconSpans(holder))
        assertEquals("One, 1 file, $dateText", holder.itemLayout.contentDescription.toString())
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.thumbnailImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)
    }

    @Test
    fun onlySubfoldersShowsOnlyFolderCount() {
        val dir = Paths.get("/tmp/mf-list/Tree")
        val adapter = adapterOf(listOf(folderItem(dir)), loaderOf { FolderPreviewSummary(null, null, 0, 4) })
        val holder = adapter.bindNew()
        assertEquals(
            dateText + separator + "$FOLDER_COUNT_ICON_PLACEHOLDER\u00A04",
            holder.descriptionText!!.text.toString()
        )
        assertEquals("Tree, 4 folders, $dateText", holder.itemLayout.contentDescription.toString())
    }

    @Test
    fun emptyFolderShowsEmptyLabel() {
        val dir = Paths.get("/tmp/mf-list/Nothing")
        val adapter = adapterOf(listOf(folderItem(dir)), loaderOf { FolderPreviewSummary(null, null, 0, 0) })
        val holder = adapter.bindNew()
        assertEquals(dateText + separator + "Empty", holder.descriptionText!!.text.toString())
        assertEquals(0, iconSpans(holder))
        assertEquals("Nothing, empty, $dateText", holder.itemLayout.contentDescription.toString())
    }

    @Test
    fun largeCountsAreCappedLikeTheGrid() {
        val dir = Paths.get("/tmp/mf-list/Huge")
        val adapter = adapterOf(listOf(folderItem(dir)), loaderOf {
            FolderPreviewSummary(null, null, 1500, 7, false, false)
        })
        val holder = adapter.bindNew()
        assertEquals(dateText + separator + counts("99+", "7+"), holder.descriptionText!!.text.toString())
        assertEquals("Huge, 99+ files, 7+ folders, $dateText", holder.itemLayout.contentDescription.toString())
    }

    @Test
    fun switchOffHidesCoverButKeepsCounts() {
        val scans = AtomicInteger(0)
        val images = Images()
        val dir = Paths.get("/tmp/mf-list/Off")
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf(scans) { FolderPreviewSummary(listOf(cover(it)), 12, 3) },
            images,
            showPreview = false
        )
        val holder = adapter.bindNew()
        assertEquals(1, scans.get())
        assertEquals(0, images.loads.get())
        assertEquals(dateText + separator + counts("12", "3"), holder.descriptionText!!.text.toString())
        assertEquals(2, iconSpans(holder))
        assertEquals(
            "Off, 12 files, 3 folders, $dateText",
            holder.itemLayout.contentDescription.toString()
        )
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.thumbnailImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)
    }

    @Test
    fun turningSwitchOffAfterLoadHidesCoverAndBadgeOnly() {
        val dir = Paths.get("/tmp/mf-list/Toggle")
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf { FolderPreviewSummary(listOf(cover(it)), 12, 3) }
        )
        val holder = adapter.bindNew()
        assertTrue(holder.folderBadgeImage!!.isVisible)
        adapter.showFolderPreview = false
        adapter.onBindViewHolder(holder, 0, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(dateText + separator + counts("12", "3"), holder.descriptionText!!.text.toString())
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)
        assertFalse(holder.thumbnailImage.isVisible)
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
    fun networkThumbnailsOffKeepsTodaysRowForRemoteFolders() {
        val scans = AtomicInteger(0)
        val images = Images()
        val dir = fakeRemoteFolderPath("smb://nas/share/Album", "Album")
        assertTrue(dir.isRemotePath)
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf(scans, readRemote = {
                false }) { FolderPreviewSummary(listOf(cover(Paths.get("/tmp"))), 5, 0)
            },
            images
        )
        val holder = adapter.bindNew()
        assertEquals(0, scans.get())
        assertEquals(0, images.loads.get())
        assertEquals(dateText, holder.descriptionText!!.text.toString())
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)
    }

    @Test
    fun brokenCoversFallBackToFolderIconButKeepCounts() {
        val dir = Paths.get("/tmp/mf-list/Broken")
        val a = dir.resolve("a.jpg")
        val b = dir.resolve("b.jpg")
        val images = Images().apply { failing = setOf(a, b) }
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf { FolderPreviewSummary(listOf(a to attrs(false), b to attrs(false)), 2, 0) },
            images
        )
        val holder = adapter.bindNew()
        assertEquals(2, images.loads.get())
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.thumbnailImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)
        assertEquals(1, iconSpans(holder))
    }

    @Test
    fun badgeAndIconFollowTheCoverThatLoadsAfterAnAudioFileWithoutPicture() {
        val dir = Paths.get("/tmp/mf-list/Album")
        val noPicture = dir.resolve("b-01.mp3")
        val withPicture = dir.resolve("b-02.mp3")
        val images = Images().apply {
            failing = setOf(noPicture)
            deferSuccess = true
        }
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf {
                FolderPreviewSummary(listOf(noPicture to attrs(false), withPicture to attrs(false)), 2, 0)
            },
            images
        )
        val holder = adapter.bindNew()
        // The first candidate failed, the second is loading: the folder icon stays, no badge yet.
        assertEquals(2, images.loads.get())
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)

        images.pendingSuccess.single()()

        assertFalse(holder.iconImage.isVisible)
        assertTrue(holder.thumbnailImage.isVisible)
        assertTrue(holder.folderBadgeImage!!.isVisible)
    }

    @Test
    fun recycledHolderIgnoresLateCoverOfPreviousFolder() {
        val withCover = Paths.get("/tmp/mf-list/A")
        val plain = Paths.get("/tmp/mf-list/B")
        val images = Images().apply { deferSuccess = true }
        val adapter = adapterOf(
            listOf(folderItem(withCover), folderItem(plain)),
            loaderOf {
                if (it == withCover) FolderPreviewSummary(listOf(cover(it)), 3, 0)
                else FolderPreviewSummary(null, null, 0, 2)
            },
            images
        )
        val positionA = adapter.positionOf(withCover)
        val positionB = adapter.positionOf(plain)
        val holder = adapter.bindNew(positionA)
        adapter.onViewRecycled(holder)
        adapter.onBindViewHolder(holder, positionB, emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        images.pendingSuccess.forEach { it() }
        assertTrue(holder.iconImage.isVisible)
        assertFalse(holder.folderBadgeImage!!.isVisible)
        assertEquals(
            dateText + separator + "$FOLDER_COUNT_ICON_PLACEHOLDER\u00A02",
            holder.descriptionText!!.text.toString()
        )
        assertEquals("B, 2 folders, $dateText", holder.itemLayout.contentDescription.toString())
    }

    @Test
    fun recycledFolderRowBoundToFileShowsFileRowWithoutCounts() {
        val dir = Paths.get("/tmp/mf-list/C")
        val file = FileItem(
            path = Paths.get("/tmp/mf-list/z.txt"),
            nameCollationKey = Collator.getInstance().getCollationKey("z.txt"),
            attributesNoFollowLinks = attrs(isDirectory = false),
            symbolicLinkTarget = null,
            symbolicLinkTargetAttributes = null,
            isHidden = false,
            mimeType = MimeType("text/plain")
        )
        val adapter = adapterOf(
            listOf(folderItem(dir), file),
            loaderOf { FolderPreviewSummary(listOf(cover(it)), 1, 1) }
        )
        val holder = adapter.bindNew(adapter.positionOf(dir))
        assertTrue(holder.folderBadgeImage!!.isVisible)
        adapter.onViewRecycled(holder)
        adapter.onBindViewHolder(holder, adapter.positionOf(file.path), emptyList())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(holder.folderBadgeImage!!.isVisible)
        assertEquals(0, iconSpans(holder))
        assertTrue(holder.itemLayout.contentDescription.isNullOrEmpty())
    }

    @Test
    fun switchingBetweenListAndGridReusesCacheAndBindsEachLayout() {
        val scans = AtomicInteger(0)
        val dir = Paths.get("/tmp/mf-list/Switch")
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf(scans) { FolderPreviewSummary(null, null, 4, 1) }
        )
        val listHolder = adapter.bindNew()
        assertEquals(2, iconSpans(listHolder))
        adapter.viewType = FileViewType.GRID
        shadowOf(Looper.getMainLooper()).idle()
        val gridHolder = adapter.bindNew()
        assertTrue(gridHolder.folderInfoLayout!!.isVisible)
        assertEquals("4", gridHolder.folderFileCountText!!.text.toString())
        adapter.viewType = FileViewType.LIST
        shadowOf(Looper.getMainLooper()).idle()
        val listAgain = adapter.bindNew()
        assertEquals(2, iconSpans(listAgain))
        assertEquals(1, scans.get())
    }

    @Test
    fun reloadInvalidatesListRowsToo() {
        val scans = AtomicInteger(0)
        val parent = Paths.get("/tmp/mf-list")
        val dir = parent.resolve("Reload")
        val adapter = adapterOf(
            listOf(folderItem(dir)),
            loaderOf(scans) { FolderPreviewSummary(null, null, 1, 0) }
        )
        adapter.bindNew()
        adapter.reloadFolderPreviews(parent)
        adapter.bindNew()
        assertEquals(2, scans.get())
    }

    private fun searchAdapter(viewType: FileViewType, dir: Path, root: Path): FileListAdapter =
        FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loaderOf { FolderPreviewSummary(null, null, 2, 1) },
            mainDispatcher = Dispatchers.Unconfined
        ).apply {
            this.viewType = viewType
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(listOf(folderItem(dir)), isSearching = true, searchDirectory = root)
            shadowOf(Looper.getMainLooper()).idle()
        }

    @Test
    fun searchHitInListReadsParentPath() {
        val root = Paths.get("/tmp/mf-search")
        val holder = searchAdapter(FileViewType.LIST, root.resolve("Trips/2025/Hit"), root).bindNew()
        assertEquals(
            "Hit, 2 files, 1 folder, $dateText, in Trips/2025",
            holder.itemLayout.contentDescription.toString()
        )
    }

    @Test
    fun searchHitInGridReadsParentPath() {
        val root = Paths.get("/tmp/mf-search")
        val holder = searchAdapter(FileViewType.GRID, root.resolve("Trips/Hit"), root).bindNew()
        assertEquals(
            "Hit, 2 files, 1 folder, $dateText, in Trips",
            holder.itemLayout.contentDescription.toString()
        )
    }

    @Test
    fun directHitWithoutParentPathKeepsDescription() {
        val root = Paths.get("/tmp/mf-search")
        val holder = searchAdapter(FileViewType.LIST, root.resolve("Hit"), root).bindNew()
        assertEquals("Hit, 2 files, 1 folder, $dateText", holder.itemLayout.contentDescription.toString())
    }

    private fun descriptionOf(viewType: FileViewType, files: Int, folders: Int, locale: String): String {
        RuntimeEnvironment.setQualifiers(locale)
        themedContext = ContextThemeWrapper(
            RuntimeEnvironment.getApplication(), R.style.Theme_MaterialFiles_Material3
        )
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loaderOf { FolderPreviewSummary(null, null, files, folders) },
            mainDispatcher = Dispatchers.Unconfined
        ).apply {
            this.viewType = viewType
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(
                listOf(folderItem(Paths.get("/tmp/mf-plurals/Box"))),
                isSearching = true,
                searchDirectory = null
            )
            shadowOf(Looper.getMainLooper()).idle()
        }
        return adapter.bindNew().itemLayout.contentDescription.toString()
    }

    private fun assertCountDescriptions(locale: String, expected: List<Pair<Pair<Int, Int>, String>>) {
        for (viewType in listOf(FileViewType.LIST, FileViewType.GRID)) {
            for ((counts, text) in expected) {
                val actual = descriptionOf(viewType, counts.first, counts.second, locale)
                assertEquals("$viewType $locale $counts", "Box, $text, $dateText", actual)
            }
        }
    }

    @Test
    fun countDescriptionsUsePluralsAndOmitZeroInListAndGridEnglish() {
        assertCountDescriptions(
            "en",
            listOf(
                (1 to 0) to "1 file",
                (0 to 1) to "1 folder",
                (5 to 1) to "5 files, 1 folder",
                (1 to 7) to "1 file, 7 folders",
                (0 to 0) to "empty"
            )
        )
    }

    @Test
    fun countDescriptionsUsePluralsAndOmitZeroInListAndGridGerman() {
        assertCountDescriptions(
            "de",
            listOf(
                (1 to 0) to "1 Datei",
                (0 to 1) to "1 Ordner",
                (5 to 1) to "5 Dateien, 1 Ordner",
                (1 to 7) to "1 Datei, 7 Ordner",
                (0 to 0) to "leer"
            )
        )
    }

    @Test
    fun folderBadgeIsAPlainOutlinedIconWithoutChipOrTint() {
        val dir = Paths.get("/tmp/mf-list/Badge")
        val holder = adapterOf(
            listOf(folderItem(dir)),
            loaderOf { FolderPreviewSummary(listOf(cover(it)), 1, 0) }
        ).bindNew()
        val badge = holder.folderBadgeImage!!
        assertTrue(badge.isVisible)
        assertEquals(null, badge.background)
        assertEquals(null, badge.imageTintList)
        assertEquals(0, badge.paddingLeft + badge.paddingTop + badge.paddingRight + badge.paddingBottom)
        assertEquals(
            R.drawable.folder_badge_18dp,
            shadowOf(badge.drawable).createdFromResId
        )
    }

    private fun countsOf(viewType: FileViewType, files: Int, truncated: Boolean): FileListAdapter.ViewHolder {
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loaderOf { FolderPreviewSummary(null, null, files, 0, !truncated, !truncated) },
            mainDispatcher = Dispatchers.Unconfined
        ).apply {
            this.viewType = viewType
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(
                listOf(folderItem(Paths.get("/tmp/mf-cap/Cap"))),
                isSearching = true,
                searchDirectory = null
            )
            shadowOf(Looper.getMainLooper()).idle()
        }
        return adapter.bindNew()
    }

    @Test
    fun countsAtAndAroundTheScanLimitInListAndGrid() {
        // 99 entries are all scanned; 100 fill the limit; more than 100 stop the scan (truncated).
        val cases = listOf(
            Triple(99, false, "99"),
            Triple(100, false, "99+"),
            Triple(100, true, "99+")
        )
        for ((files, truncated, shown) in cases) {
            val list = countsOf(FileViewType.LIST, files, truncated)
            assertEquals(dateText + separator + counts(shown, null), list.descriptionText!!.text.toString())
            assertEquals("Cap, $shown files, $dateText", list.itemLayout.contentDescription.toString())
            val grid = countsOf(FileViewType.GRID, files, truncated)
            assertEquals(shown, grid.folderFileCountText!!.text.toString())
            assertEquals("Cap, $shown files, $dateText", grid.itemLayout.contentDescription.toString())
        }
    }

    private fun mixedOf(viewType: FileViewType, summary: FolderPreviewSummary): FileListAdapter.ViewHolder {
        val adapter = FileListAdapter(
            listener = stubListener(),
            folderPreviewLoader = loaderOf { summary },
            mainDispatcher = Dispatchers.Unconfined
        ).apply {
            this.viewType = viewType
            nameEllipsize = android.text.TextUtils.TruncateAt.MIDDLE
            showFolderPreview = true
            replaceListAndIsSearching(
                listOf(folderItem(Paths.get("/tmp/mf-mixed/Mix"))),
                isSearching = true,
                searchDirectory = null
            )
            shadowOf(Looper.getMainLooper()).idle()
        }
        return adapter.bindNew()
    }

    @Test
    fun eachCounterOnlyGetsAPlusWhenItIsIncomplete() {
        data class Case(val summary: FolderPreviewSummary, val files: String, val folders: String)
        val cases = listOf(
            Case(FolderPreviewSummary(null, null, 61, 39), "61", "39"),
            Case(FolderPreviewSummary(null, null, 150, 3), "99+", "3"),
            Case(FolderPreviewSummary(null, null, 197, 3, false, false), "99+", "3+"),
            Case(FolderPreviewSummary(null, null, 100, 100, false, false), "99+", "99+")
        )
        for (case in cases) {
            val description = "Mix, ${case.files} files, ${case.folders} folders, $dateText"
            val list = mixedOf(FileViewType.LIST, case.summary)
            assertEquals(
                dateText + separator + counts(case.files, case.folders),
                list.descriptionText!!.text.toString()
            )
            assertEquals(description, list.itemLayout.contentDescription.toString())
            val grid = mixedOf(FileViewType.GRID, case.summary)
            assertEquals(case.files, grid.folderFileCountText!!.text.toString())
            assertEquals(case.folders, grid.folderSubfolderCountText!!.text.toString())
            assertEquals(description, grid.itemLayout.contentDescription.toString())
        }
    }

    @Test
    fun incompleteZeroCounterIsLeftOutEverywhere() {
        val p = FOLDER_COUNT_ICON_PLACEHOLDER
        data class Case(val summary: FolderPreviewSummary, val listText: String, val description: String)
        val cases = listOf(
            Case(
                FolderPreviewSummary(null, null, 200, 0, false, false),
                "$p\u00A099+",
                "Mix, 99+ files, $dateText"
            ),
            Case(
                FolderPreviewSummary(null, null, 0, 200, false, false),
                "$p\u00A099+",
                "Mix, 99+ folders, $dateText"
            )
        )
        for (case in cases) {
            val list = mixedOf(FileViewType.LIST, case.summary)
            assertEquals(dateText + separator + case.listText, list.descriptionText!!.text.toString())
            assertEquals(case.description, list.itemLayout.contentDescription.toString())
            val grid = mixedOf(FileViewType.GRID, case.summary)
            assertEquals(case.description, grid.itemLayout.contentDescription.toString())
            val files = grid.folderFileCountText!!
            val folders = grid.folderSubfolderCountText!!
            val shown = listOf(files, folders).filter { it.isVisible }.map { it.text.toString() }
            assertEquals(listOf("99+"), shown)
            for (text in listOf(files, folders)) {
                val icon = (text.parent as android.view.ViewGroup).let { it.getChildAt(it.indexOfChild(text) - 1) }
                assertEquals("icon next to ${text.text}", text.isVisible, icon.isVisible)
            }
        }
    }
}
