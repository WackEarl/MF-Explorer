/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.os.ParcelUuid
import android.os.TransactionTooLargeException
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.button.MaterialButtonToggleGroup
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.batchrename.BatchRenameDialogFragment
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.filejob.FileJob
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.PosixGroup
import me.zhanghai.android.files.provider.common.PosixUser
import me.zhanghai.android.files.provider.linux.LinuxFileAttributes
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.testing.TestFileSystem
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.util.Success
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowToast
import java.lang.reflect.InvocationTargetException
import java.net.URI
import java.text.Collator
import java.time.Duration
import java.util.UUID

/** The dialogs for a selection keep it out of the saved state, which only holds about 1 MB. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LargeSelectionDialogTest {
    private val context = RuntimeEnvironment.getApplication()
    private val controllers = mutableListOf<ActivityController<FileListActivity>>()

    private lateinit var fs: TestFileSystem
    private var previousService: Any? = null
    private val serviceInstance = FileJobService::class.java.getDeclaredField("instance")
        .apply { isAccessible = true }

    private enum class Kind { DELETE, ARCHIVE, BATCH_RENAME }

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt").getDeclaredField("application")
            .apply { isAccessible = true }.set(null, context)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        // Lets destroyed activities be released, which otherwise pile up over the test run.
        CustomThemeHelper.initialize(context)
        NightModeHelper.initialize(context)
        Settings.STORAGES.putValue(listOf(FileSystemRoot(null, true)))
        fs = TestFileSystem("large${System.nanoTime()}")
        FileSystemProvider.installProvider(fs.path("/").fileSystem.provider())
        fs.directory("/d")
        // A service left over by another test would take the jobs instead of leaving them pending.
        previousService = serviceInstance.get(null)
        serviceInstance.set(null, null)
        pendingJobs().clear()
        StartActivityShadow.failure = null
    }

    @After
    fun tearDown() {
        controllers.forEach { it.pause().stop().destroy() }
        settle()
        pendingJobs().clear()
        serviceInstance.set(null, previousService)
        StartActivityShadow.failure = null
    }

    @Test
    fun deleteDialogKeepsManyFilesOutOfTheSavedState() = assertSmallState(Kind.DELETE)

    @Test
    fun archiveDialogKeepsManyFilesOutOfTheSavedState() = assertSmallState(Kind.ARCHIVE)

    @Test
    fun batchRenameDialogKeepsManyFilesOutOfTheSavedState() = assertSmallState(Kind.BATCH_RENAME)

    @Test
    fun deleteDialogSurvivesRecreation() = assertRecreation(Kind.DELETE)

    @Test
    fun archiveDialogSurvivesRecreation() = assertRecreation(Kind.ARCHIVE)

    @Test
    fun batchRenameDialogSurvivesRecreation() = assertRecreation(Kind.BATCH_RENAME)

    @Test
    fun deleteTakesTheFilesSelectedWhenOpened() = assertSelectionIsCopied(Kind.DELETE)

    @Test
    fun archiveTakesTheFilesSelectedWhenOpened() = assertSelectionIsCopied(Kind.ARCHIVE)

    @Test
    fun batchRenameTakesTheFilesSelectedWhenOpened() = assertSelectionIsCopied(Kind.BATCH_RENAME)

    @Test
    fun deleteDialogClosesWithoutItsFiles() = assertClosesAfterProcessDeath(Kind.DELETE)

    @Test
    fun archiveDialogClosesWithoutItsFiles() = assertClosesAfterProcessDeath(Kind.ARCHIVE)

    @Test
    fun batchRenameDialogClosesWithoutItsFiles() = assertClosesAfterProcessDeath(Kind.BATCH_RENAME)

    @Test
    fun batchRenamePreviewShowsFiftyRowsWhenOpenedAndAfterRecreation() {
        val controller = start()
        controller.open(Kind.BATCH_RENAME, items(3000))
        assertEquals(50, controller.previewList().childCount)

        controller.recreate()
        settle()

        assertEquals(50, controller.previewList().childCount)
    }

    @Test
    fun batchRenamePreviewIsComputedOnceWhenOpenedAndOnceAfterRecreation() {
        var computations = 0
        val files = items(5, onLastModifiedTime = { index -> if (index == 0) ++computations })
        val controller = start()

        controller.open(Kind.BATCH_RENAME, files)
        assertEquals(1, computations)

        controller.recreate()
        settle()
        assertEquals(2, computations)
    }

    @Test
    fun batchRenamePreviewLoadsMoreRowsWhenScrolled() {
        val controller = start()
        controller.open(Kind.BATCH_RENAME, items(3000))

        controller.scrollToEnd()

        val list = controller.previewList()
        assertEquals(100, list.childCount)
        // The items are in descending order of name.
        assertEquals("IMG_20260101_002949.jpg", list.getChildAt(50).text(R.id.oldNameText))
    }

    @Test
    fun batchRenamePreviewStopsAtTheLastFile() {
        val controller = start()
        controller.open(Kind.BATCH_RENAME, items(60))

        controller.scrollToEnd()
        assertEquals(60, controller.previewList().childCount)
        controller.scrollToEnd()

        assertEquals(60, controller.previewList().childCount)
    }

    @Test
    fun batchRenamePreviewStartsOverWhenARuleChanges() {
        val controller = start()
        controller.open(Kind.BATCH_RENAME, items(3000))
        controller.scrollToEnd()

        controller.view<EditText>(R.id.patternEdit).setText("new_{name}.{ext}")
        settle()

        val list = controller.previewList()
        assertEquals(50, list.childCount)
        assertEquals(
            context.getString(
                R.string.batch_rename_preview_new_format, "new_IMG_20260101_002999.jpg"
            ),
            list.getChildAt(0).text(R.id.newNameText)
        )
    }

    @Test
    fun batchRenameCountsAProblemOfARowThatIsNotShown() {
        val controller = start()
        controller.open(
            Kind.BATCH_RENAME, items(3000, name = { if (it == 0) "bad.jpg" else null })
        )

        controller.searchAndReplace("bad", "/")

        assertEquals(50, controller.previewList().childCount)
        val error = controller.view<TextView>(R.id.errorText)
        assertEquals(View.VISIBLE, error.visibility)
        assertEquals(
            context.resources.getQuantityString(R.plurals.batch_rename_error_count_format, 1, 1),
            error.text.toString()
        )
        val dialog = controller.dialogs().single().dialog as AlertDialog
        assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
    }

    @Test
    fun batchRenameTakesAllFilesWithoutScrolling() {
        val controller = start()
        val files = items(3000)
        controller.open(Kind.BATCH_RENAME, files)

        controller.confirm(Kind.BATCH_RENAME)

        val job = pendingJobs().single()
        val names = job.javaClass.getDeclaredField("newNames").apply { isAccessible = true }
            .get(job)
        assertEquals(files.map { "new_${it.path.fileName}" }, names)
        assertJob(Kind.BATCH_RENAME, files.map { it.path })
    }

    @Test
    fun batchRenameSearchAndReplaceSurvivesRecreation() {
        val controller = start()
        controller.open(Kind.BATCH_RENAME, items(3))
        controller.searchAndReplace("img", "photo")
        controller.view<CheckBox>(R.id.ignoreCaseCheck).isChecked = true
        settle()

        controller.recreate()
        settle()

        assertEquals("img", controller.view<EditText>(R.id.searchEdit).text.toString())
        assertTrue(controller.view<CheckBox>(R.id.ignoreCaseCheck).isChecked)
        assertEquals(
            context.getString(
                R.string.batch_rename_preview_new_format, "photo_20260101_000002.jpg"
            ),
            controller.previewList().getChildAt(0).text(R.id.newNameText)
        )
    }

    private fun <T : View> ActivityController<FileListActivity>.view(id: Int): T =
        (dialogs().single().dialog as AlertDialog).findViewById<View>(id)!!.let {
            @Suppress("UNCHECKED_CAST")
            it as T
        }

    private fun ActivityController<FileListActivity>.previewList(): LinearLayout =
        view(R.id.previewList)

    private fun View.text(id: Int): String = findViewById<TextView>(id).text.toString()

    private fun ActivityController<FileListActivity>.scrollToEnd() {
        val scrollView = generateSequence(previewList().parent) { it.parent }
            .filterIsInstance<NestedScrollView>().first()
        scrollView.scrollTo(0, scrollView.getChildAt(0).height)
        settle()
    }

    private fun ActivityController<FileListActivity>.searchAndReplace(
        search: String,
        replacement: String
    ) {
        view<MaterialButtonToggleGroup>(R.id.modeGroup).check(R.id.searchReplaceButton)
        view<EditText>(R.id.searchEdit).setText(search)
        view<EditText>(R.id.replacementEdit).setText(replacement)
        settle()
    }

    @Test
    fun cancelReleasesTheFiles() {
        for (kind in Kind.values()) {
            val controller = start()
            controller.open(kind, items(2))
            assertEquals(1, controller.viewModel().dialogFilesCount)
            controller.click(DialogInterface.BUTTON_NEGATIVE)

            assertEquals(kind.name, 0, controller.viewModel().dialogFilesCount)
            assertTrue(pendingJobs().isEmpty())
        }
    }

    @Test
    @Config(shadows = [StartActivityShadow::class])
    fun tooManyFilesToShareShowsAToastAndKeepsTheSelection() {
        val controller = startWithSelection(items(3))
        StartActivityShadow.failure = RuntimeException(TransactionTooLargeException())

        controller.share()

        assertEquals(
            context.getString(R.string.file_share_too_many_files), ShadowToast.getTextOfLatestToast()
        )
        assertEquals(3, controller.viewModel().selectedFiles.size)
    }

    @Test
    @Config(shadows = [StartActivityShadow::class])
    fun anotherShareFailureIsRethrown() {
        val controller = startWithSelection(items(3))
        val failure = RuntimeException(IllegalStateException())
        StartActivityShadow.failure = failure

        try {
            controller.share()
            fail("The exception was swallowed")
        } catch (e: InvocationTargetException) {
            assertSame(failure, e.cause)
        }
        assertEquals(3, controller.viewModel().selectedFiles.size)
    }

    @Test
    @Config(shadows = [StartActivityShadow::class])
    fun sharingClearsTheSelection() {
        val controller = startWithSelection(items(3))

        controller.share()

        assertEquals(0, controller.viewModel().selectedFiles.size)
    }

    private fun assertSmallState(kind: Kind) {
        val controller = start()
        controller.open(kind, items(3000))

        val state = Bundle().also { controller.saveInstanceState(it) }

        val size = state.parcelledSize()
        assertTrue("Saved state of $size bytes", size < 100_000)
    }

    private fun assertRecreation(kind: Kind) {
        val controller = start()
        val files = items(5)
        controller.open(kind, files)

        controller.recreate()
        settle()

        assertEquals(1, controller.dialogs().size)
        assertEquals(1, controller.viewModel().dialogFilesCount)
        controller.confirm(kind)
        assertJob(kind, files.map { it.path })
        assertEquals(0, controller.viewModel().dialogFilesCount)
    }

    private fun assertSelectionIsCopied(kind: Kind) {
        val files = items(4)
        val controller = startWithSelection(files)
        val paths = files.map { it.path }
        controller.open(kind, controller.viewModel().selectedFiles)

        controller.viewModel().clearSelectedFiles()
        controller.viewModel().selectFiles(items(2, "other"), true)
        controller.confirm(kind)

        assertJob(kind, paths)
    }

    private fun assertClosesAfterProcessDeath(kind: Kind) {
        val first = start()
        first.open(kind, items(5))
        val saved = Bundle().also { first.saveInstanceState(it) }

        // A new controller has a new ViewModel, as after the process has died.
        val second = start(saved)

        assertTrue(second.dialogs().isEmpty())
        assertTrue(pendingJobs().isEmpty())
        second.saveInstanceState(Bundle())
    }

    /** Checks the files of the started job. Deleting and archiving sort them by URI. */
    private fun assertJob(kind: Kind, paths: List<Path>) {
        val job = pendingJobs().single()
        val field = if (kind == Kind.ARCHIVE) "sources" else "paths"
        val actual = job.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(job)
        val expected = if (kind == Kind.BATCH_RENAME) paths else paths.sortedBy { it.toUri() }
        assertEquals(expected, actual)
    }

    @Suppress("UNCHECKED_CAST")
    private fun pendingJobs(): MutableList<FileJob> =
        FileJobService::class.java.getDeclaredField("pendingJobs")
            .apply { isAccessible = true }.get(null) as MutableList<FileJob>

    /** Items in descending order of name, so that keeping the order can be told from sorting. */
    private fun items(
        count: Int,
        prefix: String = "IMG",
        name: (Int) -> String? = { null },
        onLastModifiedTime: (Int) -> Unit = {}
    ): FileItemSet {
        val time = FileTime.fromMillis(1_700_000_000_000L)
        val collator = Collator.getInstance()
        return fileItemSetOf().apply {
            for (index in count - 1 downTo 0) {
                // Not a local path: the rename preview would need the native code for one.
                val path = Paths.get(
                    URI(
                        "ftp://user@host/DCIM/Camera/" +
                            (name(index) ?: "%s_20260101_%06d.jpg".format(prefix, index))
                    )
                )
                val attributes = LinuxFileAttributes(
                    time, time, time, PosixFileType.REGULAR_FILE, 1234567L,
                    ParcelUuid(UUID(1L, index.toLong())), PosixUser(10000, null),
                    PosixGroup(1023, null), emptySet(), null
                )
                val counted = object : BasicFileAttributes by attributes {
                    override fun lastModifiedTime(): FileTime {
                        onLastModifiedTime(index)
                        return attributes.lastModifiedTime()
                    }
                }
                add(
                    FileItem(
                        path, collator.getCollationKeyForFileName(path.fileName.toString()),
                        counted, null,
                        null, false, MimeType.TEXT_PLAIN
                    )
                )
            }
        }
    }

    private fun start(state: Bundle? = null): ActivityController<FileListActivity> {
        val controller = Robolectric.buildActivity(
            FileListActivity::class.java,
            Intent(context, FileListActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(
                "${BuildConfig.APPLICATION_ID}.extra.PATH_URI", "${fs.provider().scheme}:///d"
            )
        ).create(state).start()
        if (state != null) {
            controller.restoreInstanceState(state)
        }
        controller.postCreate(state)
        // Robolectric has no external storage whose access could be asked for.
        controller.viewModel().isStorageAccessRequested = true
        controller.viewModel().isNotificationPermissionRequested = true
        controllers += controller
        controller.resume().visible()
        idleUntil { controller.viewModel().fileListStateful is Success }
        settle()
        return controller
    }

    private fun startWithSelection(files: FileItemSet): ActivityController<FileListActivity> =
        start().also {
            it.viewModel().selectFiles(files, true)
            settle()
        }

    private fun ActivityController<FileListActivity>.fragment(): FileListFragment =
        get().supportFragmentManager.findFragmentById(android.R.id.content) as FileListFragment

    private fun ActivityController<FileListActivity>.viewModel(): FileListViewModel =
        ViewModelProvider(fragment())[FileListViewModel::class.java]

    private fun ActivityController<FileListActivity>.dialogs(): List<DialogFragment> =
        fragment().childFragmentManager.fragments.filterIsInstance<DialogFragment>()

    private fun ActivityController<FileListActivity>.open(kind: Kind, files: FileItemSet) {
        when (kind) {
            Kind.DELETE -> ConfirmDeleteFilesDialogFragment.show(files, fragment())
            Kind.ARCHIVE -> CreateArchiveDialogFragment.show(files, fragment())
            Kind.BATCH_RENAME -> BatchRenameDialogFragment.show(files, fragment())
        }
        settle()
        assertEquals(1, dialogs().size)
    }

    private fun ActivityController<FileListActivity>.click(button: Int) {
        (dialogs().single().dialog as AlertDialog).getButton(button).performClick()
        settle()
    }

    private fun ActivityController<FileListActivity>.confirm(kind: Kind) {
        val dialog = dialogs().single().dialog as AlertDialog
        when (kind) {
            Kind.DELETE -> {}
            Kind.ARCHIVE -> dialog.findViewById<EditText>(R.id.nameEdit)!!.setText("archive")
            Kind.BATCH_RENAME ->
                dialog.findViewById<EditText>(R.id.patternEdit)!!.setText("new_{name}.{ext}")
        }
        click(DialogInterface.BUTTON_POSITIVE)
    }

    private fun ActivityController<FileListActivity>.share() {
        val fragment = fragment()
        FileListFragment::class.java.getDeclaredMethod("shareFiles", FileItemSet::class.java)
            .apply { isAccessible = true }
            .invoke(fragment, viewModel().selectedFiles)
    }

    private fun Bundle.parcelledSize(): Int {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(this)
            return parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    }

    private fun settle() = repeat(60) {
        Thread.sleep(5)
        idle()
    }

    private fun idleUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000L
        idle()
        while (!condition()) {
            check(System.nanoTime() < end) { "Timeout" }
            Thread.sleep(2)
            idle()
        }
    }

    /** Records nothing and throws [failure] from every activity start, if set. */
    @Implements(Activity::class)
    class StartActivityShadow : ShadowActivity() {
        @Implementation
        @Suppress("ProtectedMemberInFinalClass") // As protected as the method it replaces.
        protected fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
            failure?.let { throw it }
        }

        companion object {
            var failure: RuntimeException? = null
        }
    }
}
