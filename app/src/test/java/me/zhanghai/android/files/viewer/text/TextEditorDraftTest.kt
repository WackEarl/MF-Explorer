/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.view.View
import android.view.Window
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.testing.TestFileSystem
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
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
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID
import java.util.concurrent.TimeUnit

/** The text editor keeps typed text while saving and when the process ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TextEditorDraftTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var fs: TestFileSystem
    private val closers = mutableListOf<() -> Unit>()
    private val drafts = File(context.noBackupFilesDir, "text_editor_drafts")

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        // Without these, destroyed activities stay referenced and the test heap runs out.
        CustomThemeHelper.initialize(context)
        NightModeHelper.initialize(context)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        fs = TestFileSystem("draft${System.nanoTime()}")
        FileSystemProvider.installProvider(fs.path("/").fileSystem.provider())
        fs.file("/a.txt", "a")
        drafts.deleteRecursively()
    }

    @After
    fun tearDown() {
        closers.reversed().forEach { it() }
    }

    @Test
    fun textTypedWhileSavingIsKept() {
        val editor = openLoaded()
        editor.edit().append("b")
        editor.clickSave()
        editor.edit().append("c")
        runFileJobs()
        idleUntil("save on") { editor.isSaveEnabled() }

        assertEquals("ab", fs.content("/a.txt"))
        assertEquals("abc", editor.text())
        assertTrue(editor.isMarkedChanged())

        editor.clickSave()
        settle()
        idleUntil("written") { fs.content("/a.txt") == "abc" }
        idleUntil("unchanged") { !editor.isMarkedChanged() }
    }

    @Test
    fun savedTextIsNotMarkedAsChanged() {
        val editor = openLoaded()
        editor.edit().append("b")
        assertTrue(editor.isMarkedChangedAfterIdle())
        editor.clickSave()
        runFileJobs()
        idleUntil("written") { fs.content("/a.txt") == "ab" }
        idleUntil("unchanged") { !editor.isMarkedChanged() }
    }

    @Test
    fun savingIsPossibleAgainAfterACancelledSave() {
        fs.onWrite = { throw InterruptedIOException() }
        val editor = openLoaded()
        editor.edit().append("b")
        editor.clickSave()
        runFileJobs()
        idleUntil("save on") { editor.isSaveEnabled() }

        assertEquals("a", fs.content("/a.txt"))
        assertEquals("ab", editor.text())
        assertTrue(editor.isMarkedChanged())
    }

    @Test
    fun unsavedTextAndEncodingSurviveTheEndOfTheProcess() {
        val editor = openLoaded()
        editor.selectEncoding(StandardCharsets.ISO_8859_1.name())
        assertTrue(editor.isEncodingChecked(StandardCharsets.ISO_8859_1.name()))
        editor.edit().append("b")
        editor.edit().setSelection(1)

        val restored = restore(stop(editor))
        idleUntil("loaded") { restored.isSaveEnabled() }

        assertEquals("ab", restored.text())
        assertEquals(1, restored.edit().selectionStart)
        assertTrue(restored.isMarkedChanged())
        assertTrue(restored.isEncodingChecked(StandardCharsets.ISO_8859_1.name()))
    }

    @Test
    fun largeTextSurvivesWithoutGoingIntoTheBundle() {
        fs.file("/a.txt", "x".repeat(1024 * 1024 - 1))
        val editor = open()
        idleUntil("text") { editor.text().isNotEmpty() }
        editor.edit().append("b")

        val bundle = stop(editor)
        assertTrue(marshall(bundle).size < 100_000)
        val restored = restore(bundle)

        idleUntil("loaded") { restored.isSaveEnabled() }
        assertEquals(1024 * 1024, restored.text().length)
        assertTrue(restored.text().endsWith("xb"))
    }

    @Test
    fun reloadingAfterAFailedLoadKeepsTheRestoredTextWithoutAsking() {
        val editor = openLoaded()
        editor.edit().append("b")
        val bundle = stop(editor)
        fs.onRead = { _, _ -> throw IOException("Network is gone") }
        val restored = restore(bundle)
        idleUntil("error") { restored.hasError() }

        fs.onRead = null
        ShadowDialog.reset()
        shadowOf(restored.get()).clickMenuItem(R.id.action_reload)
        idleUntil("loaded") { restored.isSaveEnabled() }
        settle()

        assertNull(ShadowDialog.getLatestDialog())
        assertEquals("ab", restored.text())
        assertTrue(restored.isMarkedChanged())
    }

    @Test
    fun savingDeletesTheDraft() {
        val editor = openLoaded()
        editor.edit().append("b")
        val restored = restore(stop(editor))
        idleUntil("loaded") { restored.isSaveEnabled() }
        assertEquals(1, draftNames().size)

        restored.clickSave()
        runFileJobs()
        idleUntil("unchanged") { !restored.isMarkedChanged() }

        assertEquals(emptyList<String>(), draftNames())
    }

    @Test
    fun discardingDeletesTheDraft() {
        val editor = openLoaded()
        editor.edit().append("b")
        val restored = restore(stop(editor))
        idleUntil("loaded") { restored.isSaveEnabled() }
        assertEquals(1, draftNames().size)

        ShadowDialog.reset()
        restored.get().onBackPressedDispatcher.onBackPressed()
        settle()
        (ShadowDialog.getLatestDialog() as AlertDialog)
            .getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        settle()
        assertTrue(restored.get().isFinishing)
        restored.pause().stop()

        assertEquals(emptyList<String>(), draftNames())
    }

    @Test
    fun rotatingKeepsTheTextWithoutADraft() {
        val editor = openLoaded()
        editor.edit().append("b")

        editor.recreate()
        idleUntil("text") { editor.text() == "ab" }
        settle()

        assertTrue(editor.isMarkedChanged())
        assertEquals(emptyList<String>(), draftNames())
    }

    @Test
    fun savingADraftDeletesOldOnes() {
        val store = TextEditorDraftStore(context)
        val old = UUID.randomUUID().toString()
        val own = UUID.randomUUID().toString()
        store.save(old, "old")
        store.save(own, "own")
        val eightDaysAgo = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(8)
        assertTrue(File(drafts, old).setLastModified(eightDaysAgo))
        assertTrue(File(drafts, own).setLastModified(eightDaysAgo))

        store.save(own, "new")

        assertEquals(listOf(own), draftNames())
        assertEquals("new", store.load(own))
    }

    @Test
    fun anInvalidIdDoesNotLeaveTheDirectory() {
        val store = TextEditorDraftStore(context)
        val outside = File(context.noBackupFilesDir, "x")
        outside.writeText("keep")
        drafts.mkdirs()

        store.save("../x", "text")
        assertNull(store.load("../x"))
        store.delete("../x")

        assertEquals("keep", outside.readText())
        assertFalse(File(context.noBackupFilesDir, "x.tmp").exists())
        assertEquals(emptyList<String>(), draftNames())
    }

    private fun draftNames(): List<String> = drafts.list().orEmpty().toList()

    private fun intent(): Intent {
        val uri = "${fs.path("/").fileSystem.provider().scheme}:///a.txt"
        return Intent(context, TextEditorActivity::class.java)
            .putExtra("${BuildConfig.APPLICATION_ID}.extra.PATH_URI", uri)
    }

    private fun open(): ActivityController<TextEditorActivity> =
        Robolectric.buildActivity(TextEditorActivity::class.java, intent()).setup()
            .also { close(it) }

    private fun openLoaded(): ActivityController<TextEditorActivity> =
        open().also { editor -> idleUntil("text") { editor.text() == "a" } }

    private fun close(controller: ActivityController<TextEditorActivity>) {
        closers += {
            if (!controller.get().isDestroyed) {
                controller.close()
            }
        }
    }

    /** Sends the editor to the background and ends it, as the system does with the process. */
    private fun stop(editor: ActivityController<TextEditorActivity>): Bundle {
        settle()
        val bundle = Bundle()
        editor.pause().stop().saveInstanceState(bundle)
        editor.destroy()
        val bytes = marshall(bundle)
        val parcel = Parcel.obtain()
        parcel.unmarshall(bytes, 0, bytes.size)
        parcel.setDataPosition(0)
        return parcel.readBundle(javaClass.classLoader)!!.also { parcel.recycle() }
    }

    private fun marshall(bundle: Bundle): ByteArray {
        val parcel = Parcel.obtain()
        parcel.writeBundle(bundle)
        return parcel.marshall().also { parcel.recycle() }
    }

    private fun restore(bundle: Bundle): ActivityController<TextEditorActivity> =
        Robolectric.buildActivity(TextEditorActivity::class.java, intent()).setup(bundle)
            .also { close(it) }

    private fun ActivityController<TextEditorActivity>.edit(): EditText =
        get().findViewById(R.id.textEdit)

    private fun ActivityController<TextEditorActivity>.text(): String = edit().text.toString()

    private fun ActivityController<TextEditorActivity>.hasError(): Boolean =
        get().findViewById<View>(R.id.errorText).visibility == View.VISIBLE

    private fun ActivityController<TextEditorActivity>.isMarkedChanged(): Boolean =
        get().title.startsWith("*")

    private fun ActivityController<TextEditorActivity>.isMarkedChangedAfterIdle(): Boolean {
        settle()
        return isMarkedChanged()
    }

    private fun ActivityController<TextEditorActivity>.isSaveEnabled(): Boolean =
        shadowOf(get()).optionsMenu?.findItem(R.id.action_save)?.isEnabled == true

    private fun ActivityController<TextEditorActivity>.encodingItem(charsetName: String) =
        shadowOf(get()).optionsMenu.findItem(R.id.action_encoding).subMenu!!.let { menu ->
            (0 until menu.size()).map { menu.getItem(it) }
                .single { it.titleCondensed == charsetName }
        }

    private fun ActivityController<TextEditorActivity>.selectEncoding(charsetName: String) {
        get().onMenuItemSelected(Window.FEATURE_OPTIONS_PANEL, encodingItem(charsetName))
        settle()
    }

    private fun ActivityController<TextEditorActivity>.isEncodingChecked(
        charsetName: String
    ): Boolean = encodingItem(charsetName).isChecked

    private fun ActivityController<TextEditorActivity>.clickSave() {
        shadowOf(get()).clickMenuItem(R.id.action_save)
        settle()
    }

    private fun runFileJobs() {
        val service = Robolectric.buildService(FileJobService::class.java).create()
        closers += { service.destroy() }
        settle()
    }

    private fun settle() = repeat(60) {
        Thread.sleep(5)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
    }

    private fun idleUntil(what: String, condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val end = System.nanoTime() + 15_000_000_000L
        looper.idle()
        while (!condition()) {
            check(System.nanoTime() < end) { "Timeout: $what" }
            Thread.sleep(2)
            looper.idleFor(Duration.ofMillis(10))
        }
    }
}
