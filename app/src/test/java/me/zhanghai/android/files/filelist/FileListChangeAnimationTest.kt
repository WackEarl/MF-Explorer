package me.zhanghai.android.files.filelist

import android.content.Intent
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A change animation swaps a row for a new view, which cancels a touch on the old one. A touch on
 * the menu button of a row was lost that way when the directory was reloaded during the touch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileListChangeAnimationTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Settings.STORAGES.putValue(listOf(FileSystemRoot(null, true)))
        Settings.FILE_LIST_DEFAULT_DIRECTORY.putValue(Paths.get(folder.newFolder("home").path))
    }

    @Test
    fun fileListKeepsTheViewOfAChangedRow() {
        val intent = Intent(RuntimeEnvironment.getApplication(), FileListActivity::class.java)
        val activity = Robolectric.buildActivity(FileListActivity::class.java, intent)
            .create().start().postCreate(null).get()
        val fragment = activity.supportFragmentManager.fragments
            .filterIsInstance<FileListFragment>().first()
        val recyclerView = fragment.requireView().findViewById<RecyclerView>(R.id.recyclerView)
        val animator = recyclerView.itemAnimator as SimpleItemAnimator
        assertFalse(animator.supportsChangeAnimations)
    }
}
