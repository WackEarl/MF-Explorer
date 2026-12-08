/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.ViewModelProvider
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * The open tabs were gone after the image viewer: the system destroyed the file list activity
 * while the viewer was in front and recreated it in the same process, and with the setting for
 * restoring tabs off, the file list ignored its saved instance state and fell back to one tab.
 * The setting only decides about a new start of the app; it must never store anything.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenTabsSavedStateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var tabA: Path
    private lateinit var tabB: Path

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        // The providers can be installed once per class loader.
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Settings.STORAGES.putValue(listOf(FileSystemRoot(null, true)))
        Settings.FILE_LIST_DEFAULT_DIRECTORY.putValue(Paths.get(folder.newFolder("home").path))
        Settings.FILE_LIST_RESTORE_TABS.putValue(false)
        Settings.FILE_LIST_OPEN_TABS.putValue(null)
        tabA = Paths.get(folder.newFolder("a").path)
        tabB = Paths.get(folder.newFolder("b").path)
    }

    private fun intent() =
        Intent(RuntimeEnvironment.getApplication(), FileListActivity::class.java)

    private fun launch(savedState: Bundle? = null): ActivityController<FileListActivity> =
        Robolectric.buildActivity(FileListActivity::class.java, intent())
            // Not resumed: the file list asks for storage access there, which needs a device.
            .create(savedState).start().postCreate(savedState)

    private fun ActivityController<FileListActivity>.viewModel(): FileListViewModel =
        ViewModelProvider(get().supportFragmentManager.findFragmentById(android.R.id.content)!!)[
            FileListViewModel::class.java
        ]

    private fun ActivityController<FileListActivity>.tabs(): FileTabs =
        viewModel().tabsLiveData.value!!

    /** Opens two more tabs and selects the middle one of three. */
    private fun ActivityController<FileListActivity>.openTabs(): FileTabs {
        val viewModel = viewModel()
        viewModel.openTab(tabA, null)
        viewModel.openTab(tabB, null)
        viewModel.selectTab(viewModel.tabsLiveData.value!!.ids[1], null)
        return tabs()
    }

    /** The viewer comes to the front, and the system destroys the file list behind it. */
    private fun ActivityController<FileListActivity>.destroyBehindViewer(): Bundle {
        val savedState = Bundle()
        stop().saveInstanceState(savedState).destroy()
        return savedState
    }

    private fun throughParcel(bundle: Bundle): Bundle {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            return parcel.readBundle(javaClass.classLoader)!!
        } finally {
            parcel.recycle()
        }
    }

    private fun openTabsStored(): Boolean = defaultSharedPreferences.contains(
        RuntimeEnvironment.getApplication().getString(R.string.pref_key_file_list_open_tabs)
    )

    @Test
    fun withTheSettingOffARecreatedFileListKeepsItsTabsAndSelection() {
        val first = launch()
        val before = first.openTabs()
        assertEquals(3, before.paths.size)

        val recreated = launch(first.destroyBehindViewer())

        assertEquals(before.paths, recreated.tabs().paths)
        assertEquals(1, recreated.tabs().selectedIndex)
    }

    @Test
    fun withTheSettingOffTheTabsSurviveTheirSavedStateBeingParceled() {
        // Like a process the system recreates: the state comes back from a parcel.
        val first = launch()
        val before = first.openTabs()

        val recreated = launch(throughParcel(first.destroyBehindViewer()))

        assertEquals(before.paths, recreated.tabs().paths)
        assertEquals(1, recreated.tabs().selectedIndex)
    }

    @Test
    fun withTheSettingOffANewStartShowsNoOldTabs() {
        val first = launch()
        first.openTabs()
        first.get().finish()
        first.stop().destroy()

        val fresh = launch()

        assertEquals(1, fresh.tabs().paths.size)
    }

    @Test
    fun withTheSettingOffNothingIsStored() {
        val first = launch()
        first.openTabs()
        val recreated = launch(first.destroyBehindViewer())
        recreated.viewModel().openTab(Paths.get(folder.newFolder("c").path), null)
        recreated.stop().saveInstanceState(Bundle())

        assertFalse(openTabsStored())
    }

    @Test
    fun theSavedStateHoldsAtMostTheTabsThatCanBeOpen() {
        val first = launch()
        val viewModel = first.viewModel()
        repeat(FileListViewModel.MAX_TABS + 2) {
            viewModel.openTab(Paths.get(folder.newFolder("t$it").path), null)
        }
        val savedState = first.destroyBehindViewer()

        val recreated = launch(savedState)

        assertEquals(FileListViewModel.MAX_TABS, recreated.tabs().paths.size)
    }
}
