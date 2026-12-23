/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import androidx.appcompat.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java8.nio.file.Path
import me.zhanghai.android.files.filejob.FileJobConflictDialogActivity
import me.zhanghai.android.files.filejob.FileJobConflictDialogFragment
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.util.getArgs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * T-1: restoring a file over a folder, or a folder over a file, through the restore job and its
 * conflict dialog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashRestoreConflictFlowTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var base: File
    private lateinit var root: Path
    private lateinit var store: TrashStore
    private lateinit var service: FileJobService
    private val executor = Executors.newSingleThreadExecutor()
    private var dialogs = 0

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
        me.zhanghai.android.files.settings.Settings.ROOT_STRATEGY.putValue(
            me.zhanghai.android.files.provider.root.RootStrategy.NEVER
        )
        me.zhanghai.android.files.app.installProviderHooks()
        base = folder.newFolder("storage")
        root = JvmTestFileSystem(base).path("/")
        store = TrashStore(root)
        service = Robolectric.buildService(FileJobService::class.java).create().get()
        (ProcessLifecycleOwner.get())
        ProcessLifecycleOwner.get().lifecycle.let {
            (it as androidx.lifecycle.LifecycleRegistry).currentState = Lifecycle.State.STARTED
        }
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    private fun file(relative: String, content: String): Path {
        val path = root.resolve(relative)
        path.parent.createDirectoriesIfMissing()
        path.newOutputStream().use { it.write(content.toByteArray()) }
        return path
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) {
                return
            }
            Thread.sleep(10)
        }
        throw AssertionError("Timed out: " + what)
    }

    /** Answers the next conflict dialog of the restore job with [button]. */
    private fun answerNextDialog(button: Int) {
        val application = RuntimeEnvironment.getApplication()
        var intent: Intent? = null
        waitFor("conflict dialog " + (dialogs + 1)) {
            intent = shadowOf(application).nextStartedActivity
            intent != null
        }
        dialogs++
        val controller: ActivityController<FileJobConflictDialogActivity> =
            Robolectric.buildActivity(FileJobConflictDialogActivity::class.java, intent)
                .create().start().resume().visible()
        controller.get().supportFragmentManager.executePendingTransactions()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(button).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        controller.pause().stop().destroy()
    }

    private fun restore(entry: TrashEntry) =
        executor.submit { RestoreFromTrashJob(root, listOf(entry.container)).runOn(service) }

    @Test
    fun replacingAFolderByARestoredFileIsReportedAndTheDialogIsShownAgain() {
        val path = file("docs/a", "file")
        val entry = (store.moveToTrash(path) as TrashStore.MoveResult.Moved).entry
        File(base, "docs/a").mkdirs()
        File(base, "docs/a/inside.txt").writeText("folder")

        val job = restore(entry)
        answerNextDialog(DialogInterface.BUTTON_POSITIVE)
        // The type conflict is reported, and the user is asked again instead of nothing happening.
        answerNextDialog(DialogInterface.BUTTON_NEGATIVE)
        job.get(10, TimeUnit.SECONDS)

        assertTrue("the folder at the original location stays", File(base, "docs/a/inside.txt").isFile)
        assertEquals("file", String(java.nio.file.Files.readAllBytes(File(base, entry.item.toString().trimStart('/')).toPath())))
        assertEquals(1, store.list().size)
    }

    @Test
    fun replacingAFileByARestoredFolderIsReportedAndTheDialogIsShownAgain() {
        File(base, "docs/a").mkdirs()
        File(base, "docs/a/inside.txt").writeText("folder")
        val entry = (store.moveToTrash(root.resolve("docs/a")) as TrashStore.MoveResult.Moved).entry
        File(base, "docs/a").writeText("file")

        val job = restore(entry)
        answerNextDialog(DialogInterface.BUTTON_POSITIVE)
        answerNextDialog(DialogInterface.BUTTON_NEGATIVE)
        job.get(10, TimeUnit.SECONDS)

        assertEquals("file", File(base, "docs/a").readText())
        assertEquals(1, store.list().size)
    }

    @Test
    fun replacingAFileByARestoredFileStillWorks() {
        // Guard: the same type is still replaced.
        val path = file("docs/a", "trashed")
        val entry = (store.moveToTrash(path) as TrashStore.MoveResult.Moved).entry
        File(base, "docs/a").writeText("newer")

        val job = restore(entry)
        answerNextDialog(DialogInterface.BUTTON_POSITIVE)
        job.get(10, TimeUnit.SECONDS)

        assertEquals("trashed", File(base, "docs/a").readText())
        assertTrue(store.list().isEmpty())
    }
}
