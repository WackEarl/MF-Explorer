/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.batchrename.JvmTestFileSystem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.smb.SmbFileSystemProvider
import me.zhanghai.android.files.provider.smb.client.Authority
import me.zhanghai.android.files.util.putArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** Review findings N-2 and N-3 of the batch rename, as the user sees them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class BatchRenameCosmeticJobTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var directory: File
    private lateinit var fileSystem: JvmTestFileSystem

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        ShadowToast.reset()
        ShadowBackgroundActivityStarter.reset()
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        // The native syscalls of the Linux provider are not available in unit tests, so the job
        // runs on a JVM file system backed by a real folder.
        val base = temporaryFolder.newFolder("base")
        fileSystem = JvmTestFileSystem(base)
        directory = File(base, "dir").apply { mkdir() }
    }

    private fun path(name: String) = fileSystem.path("/dir/$name")

    private fun shownToasts(): List<String> {
        shadowOf(Looper.getMainLooper()).idle()
        return List(ShadowToast.shownToastCount()) { ShadowToast.getTextOfLatestToast() }
    }

    // N-2: an unexpected error shows one toast that also contains the summary.
    @Test
    fun anUnexpectedErrorShowsOneCombinedToast() {
        File(directory, "a.txt").writeText("a")
        File(directory, "b.txt").writeText("b")
        // The target is a folder, so replacing is not allowed and the conflict dialog is asked
        // for. The dialog cannot be shown (see ShadowBackgroundActivityStarter), which is an
        // unexpected error that stops the batch.
        File(directory, "taken").mkdir()
        val service = Robolectric.buildService(FileJobService::class.java).create().get()
        BatchRenameFileJob(
            listOf(path("a.txt"), path("b.txt")), listOf("taken", "c.txt")
        ).runOn(service)
        val toasts = shownToasts()
        assertEquals(toasts.toString(), 1, toasts.size)
        // The one toast names both the outcome of the batch and the error.
        assertTrue(toasts.single(), "dialog unavailable" in toasts.single())
        assertTrue(toasts.single(), "renamed" in toasts.single())
        // Nothing is left under a temporary name.
        assertEquals(setOf("a.txt", "b.txt", "taken"), directory.list()!!.toSet())
    }

    // N-2: leftover temporary names are named with their folder, in the same single toast.
    @Test
    fun leftoversAreNamedWithTheirFolderInTheCombinedToast() {
        assumeTrue(System.getProperty("user.name") != "root")
        File(directory, "a.txt").writeText("a")
        File(directory, "b.txt").writeText("b")
        File(directory, "taken").mkdir()
        // While the dialog is asked for, both items are parked under temporary names. Making the
        // folder read-only then lets neither the rename nor the restore succeed.
        ShadowBackgroundActivityStarter.beforeFailure = { directory.setWritable(false) }
        val service = Robolectric.buildService(FileJobService::class.java).create().get()
        try {
            BatchRenameFileJob(
                listOf(path("a.txt"), path("b.txt")), listOf("taken", "c.txt")
            ).runOn(service)
        } finally {
            directory.setWritable(true)
        }
        val toasts = shownToasts()
        assertEquals(toasts.toString(), 1, toasts.size)
        val toast = toasts.single()
        assertTrue(toast, "Still under a temporary name: " in toast)
        val leftovers = directory.list()!!.filter { it != "taken" }.sorted()
        val folder = path("a.txt").parent!!.toUri().toString().trimEnd('/')
        assertEquals(leftovers.toString(), 2, leftovers.size)
        for (leftover in leftovers) {
            assertTrue("$toast lacks $folder/$leftover", "$folder/$leftover" in toast)
        }
    }

    private fun conflictDialog(
        target: FileItem,
        source: FileItem,
        allowReplace: Boolean
    ): ActivityController<FileJobConflictDialogActivity> {
        val intent = Intent(
            RuntimeEnvironment.getApplication() as Context, FileJobConflictDialogActivity::class.java
        ).putArgs(
            FileJobConflictDialogFragment.Args(source, target, CopyMoveType.MOVE, allowReplace, null) {
                    _, _, _ ->
            }
        )
        return Robolectric.buildActivity(FileJobConflictDialogActivity::class.java, intent).setup()
    }

    private fun dialogOf(controller: ActivityController<FileJobConflictDialogActivity>): AlertDialog {
        val fragment = controller.get().supportFragmentManager.findFragmentByTag(
            FileJobConflictDialogFragment::class.java.name
        ) as FileJobConflictDialogFragment
        return fragment.dialog as AlertDialog
    }

    private fun localItem(name: String, content: String = "x"): FileItem {
        File(directory, name).writeText(content)
        return path(name).loadFileItem()
    }

    // N-3: the name field of the conflict dialog rejects characters the storage does not allow.
    @Test
    fun conflictDialogRejectsCharactersTheStorageDoesNotAllow() {
        val local = localItem("taken.txt")
        val smb = SmbFileSystemProvider.getOrNewFileSystem(
            Authority("10.0.2.2", Authority.DEFAULT_PORT, "user", null)
        )
        val smbItem = local.copy(path = smb.getPath("/share/taken.txt"))
        for (allowReplace in listOf(false, true)) {
            val controller = conflictDialog(smbItem, smbItem.copy(path = smb.getPath("/share/a.txt")), allowReplace)
            val dialog = dialogOf(controller)
            val edit = dialog.findViewById<TextInputEditText>(R.id.nameEdit)!!
            val layout = dialog.findViewById<TextInputLayout>(R.id.nameLayout)!!
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            edit.setText("a:b.txt")
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("allowReplace=$allowReplace: ':' accepted on SMB", positive.isEnabled)
            assertNotNull("allowReplace=$allowReplace: no error shown", layout.error)
            edit.setText("a-b.txt")
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("allowReplace=$allowReplace: valid name rejected", positive.isEnabled)
            assertEquals(null, layout.error)
            controller.destroy()
        }
    }

    // A name that is always invalid is rejected on every storage, also on a replace conflict.
    @Test
    fun conflictDialogRejectsInvalidNamesOnReplaceConflicts() {
        val target = localItem("taken.txt")
        val source = localItem("a.txt")
        val controller = conflictDialog(target, source, allowReplace = true)
        val dialog = dialogOf(controller)
        val edit = dialog.findViewById<TextInputEditText>(R.id.nameEdit)!!
        val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        edit.setText("a/b.txt")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(positive.isEnabled)
        // Back to the existing name: replacing is offered again.
        edit.setText("taken.txt")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(positive.isEnabled)
    }

    // On a case-sensitive storage such as ext4 the colon is allowed.
    @Test
    fun conflictDialogAllowsCharactersOfCaseSensitiveStorage() {
        assumeTrue(System.getProperty("user.name") != "root")
        val target = localItem("taken.txt")
        val source = localItem("a.txt")
        val type = java.nio.file.Files.getFileStore(directory.toPath()).type()
        assumeTrue("file system $type", type in setOf("ext2", "ext3", "ext4", "f2fs", "xfs", "btrfs", "tmpfs", "overlay", "overlayfs"))
        val controller = conflictDialog(target, source, allowReplace = false)
        val dialog = dialogOf(controller)
        val edit = dialog.findViewById<TextInputEditText>(R.id.nameEdit)!!
        edit.setText("a:b.txt")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
    }
}
