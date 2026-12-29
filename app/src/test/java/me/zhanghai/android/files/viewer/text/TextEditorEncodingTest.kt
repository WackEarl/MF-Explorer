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
import android.view.Window
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.readAllBytes
import me.zhanghai.android.files.testing.TestFileSystem
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Duration

/** The text editor does not lose characters of files in another encoding. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TextEditorEncodingTest {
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
        fs = TestFileSystem("encoding${System.nanoTime()}")
        FileSystemProvider.installProvider(fs.path("/").fileSystem.provider())
        ShadowDialog.reset()
        drafts.deleteRecursively()
    }

    @After
    fun tearDown() {
        closers.reversed().forEach { it() }
    }

    @Test
    fun aFileThatDoesNotFitTheEncodingIsReadOnly() {
        val editor = openLatin1()

        assertEquals(1, showingDialogs().size)
        assertEquals(
            context.getString(R.string.text_editor_encoding_mismatch_message, "UTF-8"),
            dialogMessage()
        )
        assertFalse(editor.isSaveEnabled())
        assertEquals("Read-only", editor.subtitle())
        val shown = editor.text()
        editor.edit().append("!")
        assertEquals(shown, editor.text())
        assertArrayEquals(GREETING.toByteArray(ISO_8859_1), bytes())
    }

    @Test
    fun deletingAndOverwritingKeepTheFileReadOnly() {
        val editor = openLatin1()
        val shown = editor.text()

        editor.edit().text.delete(0, 1)
        editor.edit().text.replace(0, 2, "x")
        settle()

        assertEquals(shown, editor.text())
        assertFalse(editor.isMarkedChanged())
        assertEquals("Read-only", editor.subtitle())
        assertFalse(editor.isSaveEnabled())

        editor.selectEncoding(ISO_8859_1.name())
        idleUntil("editable") { editor.text() == GREETING }
        editor.edit().text.delete(0, 1)
        settle()

        assertEquals(GREETING.drop(1), editor.text())
        assertTrue(editor.isMarkedChanged())
    }

    @Test
    fun rotatingDoesNotShowTheMessageAgain() {
        val editor = openLatin1()

        editor.recreate()
        settle()

        assertEquals(1, showingDialogs().size)
        assertFalse(editor.isSaveEnabled())
        clickDialog(DialogInterface.BUTTON_POSITIVE)
        editor.recreate()
        settle()
        assertEquals(0, showingDialogs().size)
        assertEquals("Read-only", editor.subtitle())
        val shown = editor.text()
        editor.edit().append("!")
        assertEquals(shown, editor.text())
        assertFalse(editor.isSaveEnabled())
    }

    @Test
    fun aFittingEncodingMakesTheFileEditableAgain() {
        val editor = openLatin1()
        clickDialog(DialogInterface.BUTTON_POSITIVE)

        editor.selectEncoding(ISO_8859_1.name())
        idleUntil("editable") { editor.text() == GREETING }
        settle()

        assertEquals(0, showingDialogs().size)
        assertEquals(null, editor.subtitle())
        editor.edit().append("!")
        save(editor)
        idleUntil("written") { bytes().contentEquals("$GREETING!".toByteArray(ISO_8859_1)) }
    }

    @Test
    fun switchingTheEncodingAndBackChangesNothing() {
        fs.file("/a.txt", GREETING.toByteArray(UTF_8))
        val editor = open(GREETING)

        editor.selectEncoding(ISO_8859_1.name())
        editor.selectEncoding(UTF_8.name())
        idleUntil("text") { editor.text() == GREETING }

        assertArrayEquals(GREETING.toByteArray(UTF_8), bytes())
        assertFalse(editor.isMarkedChanged())
        assertEquals(0, showingDialogs().size)
    }

    @Test
    fun keepingTheTextSavesItInTheNewEncoding() {
        val editor = openChangedAndChooseLatin1()

        clickDialog(DialogInterface.BUTTON_POSITIVE)
        save(editor)
        idleUntil("written") { bytes().contentEquals("$GREETING!".toByteArray(ISO_8859_1)) }
        idleUntil("unchanged") { !editor.isMarkedChanged() }
        settle()

        assertEquals(0, showingDialogs().size)
        editor.edit().append("?")
        save(editor)
        idleUntil("again") { bytes().contentEquals("$GREETING!?".toByteArray(ISO_8859_1)) }
    }

    @Test
    fun reloadingInTheNewEncodingDropsTheChangeWithoutReading() {
        val editor = openChangedAndChooseLatin1()
        var reads = 0
        fs.onRead = { _, _ -> reads++ }

        clickDialog(DialogInterface.BUTTON_NEGATIVE)
        val expected = String(GREETING.toByteArray(UTF_8), ISO_8859_1)
        idleUntil("reread") { editor.text() == expected }

        assertFalse(editor.isMarkedChanged())
        assertTrue(editor.isEncodingChecked(ISO_8859_1.name()))
        assertEquals(0, reads)
    }

    @Test
    fun reloadingInTheReadingEncodingAfterKeepingDropsTheChange() {
        fs.file("/a.txt", GREETING.toByteArray(ISO_8859_1))
        val editor = open()
        clickDialog(DialogInterface.BUTTON_POSITIVE)
        editor.selectEncoding(ISO_8859_1.name())
        idleUntil("text") { editor.text() == GREETING }
        editor.edit().append("!")
        editor.selectEncoding(UTF_8.name())
        clickDialog(DialogInterface.BUTTON_POSITIVE)
        editor.selectEncoding(ISO_8859_1.name())

        clickDialog(DialogInterface.BUTTON_NEGATIVE)
        idleUntil("reread") { editor.text() == GREETING }

        assertFalse(editor.isMarkedChanged())
    }

    @Test
    fun cancellingTheChoiceChangesNothing() {
        val editor = openChangedAndChooseLatin1()

        clickDialog(DialogInterface.BUTTON_NEUTRAL)

        assertEquals("$GREETING!", editor.text())
        assertTrue(editor.isMarkedChanged())
        assertTrue(editor.isEncodingChecked(UTF_8.name()))
    }

    @Test
    fun discardingAfterKeepingReturnsToTheReadingEncoding() {
        val editor = openLatin1ChangedAndKeptAsUtf8()

        shadowOf(editor.get()).clickMenuItem(R.id.action_reload)
        settle()
        clickDialog(DialogInterface.BUTTON_NEGATIVE)
        idleUntil("reread") { editor.text() == GREETING }
        settle()

        assertTrue(editor.isEncodingChecked(ISO_8859_1.name()))
        assertFalse(editor.isMarkedChanged())
        assertEquals(null, editor.subtitle())
        assertTrue(editor.isSaveEnabled())
    }

    @Test
    fun bothEncodingsSurviveTheEndOfTheProcess() {
        val editor = openLatin1ChangedAndKeptAsUtf8()

        val restored = restore(stop(editor))
        idleUntil("loaded") { restored.isSaveEnabled() }

        assertEquals("$GREETING!", restored.text())
        save(restored)
        idleUntil("written") { bytes().contentEquals("$GREETING!".toByteArray(UTF_8)) }
    }

    @Test
    fun savingCharactersOutsideTheEncodingAsksFirst() {
        val editor = openEuroInLatin1()

        assertEquals(
            context.getString(R.string.text_editor_unencodable_message, "ISO-8859-1"),
            dialogMessage()
        )
        assertArrayEquals("a".toByteArray(), bytes())
    }

    @Test
    fun keepEditingWritesNothing() {
        val editor = openEuroInLatin1()

        clickDialog(DialogInterface.BUTTON_POSITIVE)
        runFileJobs()

        assertArrayEquals("a".toByteArray(), bytes())
        assertEquals("a\u20ac", editor.text())
        assertTrue(editor.isMarkedChanged())
    }

    @Test
    fun savingAnywayKeepsTheOriginalTextInTheField() {
        val editor = openEuroInLatin1()

        clickDialog(DialogInterface.BUTTON_NEGATIVE)
        runFileJobs()
        idleUntil("written") { bytes().contentEquals("a?".toByteArray()) }
        idleUntil("save on") { editor.isSaveEnabled() }
        settle()

        assertEquals("a\u20ac", editor.text())
        assertTrue(editor.isMarkedChanged())
    }

    @Test
    fun theEncodingCannotBeChangedWhileSaving() {
        fs.file("/a.txt", "a")
        val editor = open("a")
        editor.edit().append("b")

        editor.clickSave()

        assertFalse(editor.encodingItem(ISO_8859_1.name()).isEnabled)
        runFileJobs()
        idleUntil("menu on") { editor.encodingItem(ISO_8859_1.name()).isEnabled }
    }

    private fun openLatin1(): ActivityController<TextEditorActivity> {
        fs.file("/a.txt", GREETING.toByteArray(ISO_8859_1))
        return open().also { settle() }
    }

    private fun openChangedAndChooseLatin1(): ActivityController<TextEditorActivity> {
        fs.file("/a.txt", GREETING.toByteArray(UTF_8))
        val editor = open(GREETING)
        editor.edit().append("!")
        settle()
        editor.selectEncoding(ISO_8859_1.name())
        return editor
    }

    private fun openLatin1ChangedAndKeptAsUtf8(): ActivityController<TextEditorActivity> {
        val editor = openLatin1()
        clickDialog(DialogInterface.BUTTON_POSITIVE)
        editor.selectEncoding(ISO_8859_1.name())
        idleUntil("text") { editor.text() == GREETING }
        editor.edit().append("!")
        settle()
        editor.selectEncoding(UTF_8.name())
        clickDialog(DialogInterface.BUTTON_POSITIVE)
        return editor
    }

    private fun openEuroInLatin1(): ActivityController<TextEditorActivity> {
        fs.file("/a.txt", "a")
        val editor = open("a")
        editor.selectEncoding(ISO_8859_1.name())
        editor.edit().append("\u20ac")
        editor.clickSave()
        return editor
    }

    private fun save(editor: ActivityController<TextEditorActivity>) {
        settle()
        editor.clickSave()
        runFileJobs()
    }

    private fun bytes(): ByteArray = fs.path("/a.txt").readAllBytes()

    private fun showingDialogs(): List<AlertDialog> =
        ShadowDialog.getShownDialogs().filterIsInstance<AlertDialog>().filter { it.isShowing }

    private fun dialogMessage(): String =
        showingDialogs().single().findViewById<TextView>(android.R.id.message)!!.text.toString()

    private fun clickDialog(button: Int) {
        settle()
        showingDialogs().single().getButton(button).performClick()
        settle()
    }

    private fun ActivityController<TextEditorActivity>.subtitle(): String? =
        get().findViewById<Toolbar>(R.id.toolbar).subtitle?.toString()

    private fun intent(): Intent {
        val uri = "${fs.path("/").fileSystem.provider().scheme}:///a.txt"
        return Intent(context, TextEditorActivity::class.java)
            .putExtra("${BuildConfig.APPLICATION_ID}.extra.PATH_URI", uri)
    }

    private fun open(): ActivityController<TextEditorActivity> =
        Robolectric.buildActivity(TextEditorActivity::class.java, intent()).setup()
            .also { close(it) }

    private fun open(text: String): ActivityController<TextEditorActivity> =
        open().also { editor -> idleUntil("text") { editor.text() == text } }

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

    private fun ActivityController<TextEditorActivity>.isMarkedChanged(): Boolean =
        get().title.startsWith("*")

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

    private companion object {
        const val GREETING = "Gr\u00fc\u00dfe"
    }
}
