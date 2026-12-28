/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.ViewModelProvider
import java8.nio.file.Paths
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.testing.TestFileSystem
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.extraPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** "Save as" asks before it takes an existing file, whatever the file list shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CreateFileTargetCheckTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var fs: TestFileSystem
    private val latches = mutableListOf<CountDownLatch>()
    private val lookups = CopyOnWriteArrayList<String>()
    private val pickers = mutableListOf<ActivityController<FileListActivity>>()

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
        Settings.FILE_LIST_DEFAULT_DIRECTORY.putValue(Paths.get(context.filesDir.path))
        fs = TestFileSystem("create${System.nanoTime()}")
        FileSystemProvider.installProvider(fs.path("/").fileSystem.provider())
        fs.directory("/d")
        fs.file("/d/a.txt", "old")
    }

    @After
    fun tearDown() {
        latches.forEach { it.countDown() }
        pickers.forEach { it.pause().stop().destroy() }
        settle()
    }

    @Test
    fun anExistingNameAsksWhenTheFolderIsListed() {
        val picker = listedPicker("a.txt")

        picker.tapCreate()

        picker.assertAsksFor("a.txt")
    }

    @Test
    fun anExistingNameAsksWhileTheFolderIsLoading() {
        val latch = latch()
        fs.onList = { latch.await() }
        val picker = picker("a.txt")
        settle()
        assertTrue(picker.viewModel().fileListStateful is Loading)

        picker.tapCreate()

        picker.assertAsksFor("a.txt")
    }

    @Test
    fun anExistingNameAsksWhenLoadingFailed() {
        fs.onList = { throw IOException("listing failed") }
        val picker = picker("a.txt")
        idleUntil { picker.viewModel().fileListStateful is Failure }

        picker.tapCreate()

        picker.assertAsksFor("a.txt")
    }

    @Test
    fun anExistingNameAsksWhenASearchDoesNotShowIt() {
        fs.file("/d/b.txt", "b")
        val picker = listedPicker("a.txt")
        picker.search("b.txt")

        picker.tapCreate()

        picker.assertAsksFor("a.txt")
    }

    @Test
    fun aSearchHitInASubfolderIsNotTheTarget() {
        fs.directory("/e")
        fs.directory("/e/sub")
        fs.file("/e/sub/a.txt", "other")
        val picker = listedPicker("a.txt", "/e")
        picker.search("a.txt")

        picker.tapCreate()

        assertNull(picker.dialog())
        assertEquals("/e/a.txt", picker.result())
    }

    @Test
    fun aNewNameIsPickedWithoutAsking() {
        val picker = listedPicker("new.txt")

        picker.tapCreate()

        assertNull(picker.dialog())
        assertEquals("/d/new.txt", picker.result())
    }

    @Test
    fun aFailedCheckAsksAndOkPicksThatPath() {
        val picker = listedPicker("new.txt")
        fs.onReadAttributes = { throw IOException("lookup failed") }

        picker.tapCreate()
        picker.assertAsksFor("new.txt")
        picker.click(AlertDialog.BUTTON_POSITIVE)

        assertEquals("/d/new.txt", picker.result())
    }

    @Test
    fun cancelKeepsThePickerOpen() {
        val picker = listedPicker("a.txt")

        picker.tapCreate()
        picker.click(AlertDialog.BUTTON_NEGATIVE)

        assertNull(picker.dialog())
        assertFalse(picker.get().isFinishing)
    }

    @Test
    fun tappingTwiceChecksOnce() {
        val picker = listedPicker("a.txt")
        val latch = holdLookups()

        picker.tapCreate()
        picker.tapCreate()
        latch.countDown()
        settle()

        assertEquals(listOf("/d/a.txt"), lookups.toList())
        assertEquals(1, picker.dialogs().size)
    }

    @Test
    fun onlyTheCheckOfTheNameTappedLastCounts() {
        val picker = listedPicker("a.txt")
        val latch = holdLookups()

        picker.tapCreate()
        picker.nameEdit().setText("new.txt")
        picker.tapCreate()
        latch.countDown()
        settle()

        assertNull(picker.dialog())
        assertEquals("/d/new.txt", picker.result())
    }

    @Test
    fun aNameChangedWithoutTappingAgainDropsTheResult() {
        for (name in listOf("a.txt", "new.txt")) {
            val picker = listedPicker(name)
            val latch = holdLookups()

            picker.tapCreate()
            picker.nameEdit().setText("other.txt")
            latch.countDown()
            settle()

            assertNull(picker.dialog())
            assertFalse(picker.get().isFinishing)
            fs.onReadAttributes = null
        }
    }

    @Test
    fun changingTheFolderDropsTheCheck() {
        fs.directory("/e")
        val picker = listedPicker("new.txt")
        val latch = holdLookups()

        picker.tapCreate()
        picker.viewModel().navigateTo(Bundle(), fs.path("/e"))
        picker.viewModel().navigateUp()
        settle()
        latch.countDown()
        settle()

        assertNull(picker.dialog())
        assertFalse(picker.get().isFinishing)
    }

    @Test
    fun tappingAFileInTheListDropsTheCheck() {
        fs.file("/d/b.txt", "b")
        // The same name as the tapped file, so that only dropping the check keeps a second
        // dialog away.
        val picker = listedPicker("b.txt")
        val file = fs.path("/d/b.txt").loadFileItem()
        val latch = holdLookups()

        picker.tapCreate()
        picker.fragment().openFile(file)
        latch.countDown()
        settle()

        picker.assertAsksFor("b.txt")
    }

    @Test
    fun recreatingTheActivityAsksOnceAndPicksNothing() {
        val picker = listedPicker("a.txt")
        val latch = holdLookups()

        picker.tapCreate()
        picker.recreate()
        settle()
        latch.countDown()
        settle()
        picker.assertAsksFor("a.txt")

        picker.recreate()
        settle()

        picker.assertAsksFor("a.txt")
        assertNull(picker.result())
    }

    private fun latch(): CountDownLatch = CountDownLatch(1).also { latches += it }

    /** Records the lookups from now on and holds them until the returned latch opens. */
    private fun holdLookups(): CountDownLatch {
        val latch = latch()
        fs.onReadAttributes = {
            lookups += it
            latch.await()
        }
        return latch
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

    private fun picker(
        name: String,
        directory: String = "/d"
    ): ActivityController<FileListActivity> {
        val intent = Intent(context, FileListActivity::class.java)
            .setAction(Intent.ACTION_CREATE_DOCUMENT)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TITLE, name)
            .putExtra(
                "${BuildConfig.APPLICATION_ID}.extra.PATH_URI",
                "${fs.provider().scheme}://$directory"
            )
        val controller = Robolectric.buildActivity(FileListActivity::class.java, intent)
            .create().start().postCreate(null)
        // Robolectric has no external storage whose access could be asked for.
        controller.viewModel().isStorageAccessRequested = true
        pickers += controller
        return controller.resume().visible()
    }

    private fun listedPicker(
        name: String,
        directory: String = "/d"
    ): ActivityController<FileListActivity> =
        picker(name, directory).also {
            idleUntil { it.viewModel().fileListStateful is Success }
        }

    private fun ActivityController<FileListActivity>.fragment(): FileListFragment =
        get().supportFragmentManager.findFragmentById(android.R.id.content) as FileListFragment

    private fun ActivityController<FileListActivity>.viewModel(): FileListViewModel =
        ViewModelProvider(fragment())[FileListViewModel::class.java]

    private fun ActivityController<FileListActivity>.nameEdit(): EditText =
        get().findViewById(R.id.bottomCreateFileNameEdit)

    private fun ActivityController<FileListActivity>.search(query: String) {
        viewModel().search(query)
        settle()
        idleUntil { viewModel().fileListStateful is Success }
    }

    private fun ActivityController<FileListActivity>.tapCreate() {
        val toolbar = get().findViewById<Toolbar>(R.id.bottomToolbar)
        assertTrue(toolbar.menu.performIdentifierAction(R.id.action_create, 0))
        settle()
    }

    private fun ActivityController<FileListActivity>.dialogs() =
        fragment().childFragmentManager.fragments
            .filterIsInstance<ConfirmReplaceFileDialogFragment>()

    private fun ActivityController<FileListActivity>.dialog(): AlertDialog? =
        dialogs().singleOrNull()?.dialog as AlertDialog?

    private fun ActivityController<FileListActivity>.assertAsksFor(name: String) {
        assertEquals(1, dialogs().size)
        assertEquals(
            context.getString(R.string.file_replace_message_format, name),
            dialog()!!.findViewById<TextView>(android.R.id.message)!!.text.toString()
        )
        assertFalse(get().isFinishing)
    }

    private fun ActivityController<FileListActivity>.click(button: Int) {
        dialog()!!.getButton(button).performClick()
        settle()
    }

    private fun ActivityController<FileListActivity>.result(): String? =
        shadowOf(get()).resultIntent?.extraPath?.toString()
}
