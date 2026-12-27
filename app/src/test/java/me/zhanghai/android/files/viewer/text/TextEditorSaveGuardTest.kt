/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.EditText
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The text editor only saves text that it has loaded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TextEditorSaveGuardTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var fs: TestFileSystem
    private val closers = mutableListOf<() -> Unit>()

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        fs = TestFileSystem("editor${System.nanoTime()}")
        FileSystemProvider.installProvider(fs.path("/").fileSystem.provider())
    }

    @After
    fun tearDown() {
        closers.reversed().forEach { it() }
    }

    @Test
    fun saveIsOffAfterAFailedLoadAndKeepsTheFile() {
        val content = ByteArray(2 * 1024 * 1024) { 'x'.code.toByte() }
        fs.file("/big.log", content)
        val editor = open("/big.log")
        idleUntil("error") { editor.hasError() }

        assertFalse(editor.isSaveEnabled())
        editor.clickSave()
        runFileJobs()
        assertEquals(content.size, fs.content("/big.log")!!.length)
    }

    @Test
    fun saveIsOffWhileLoadingAndKeepsTheFile() {
        fs.file("/a.txt", "content")
        val release = CountDownLatch(1)
        closers += { release.countDown() }
        fs.onRead = { _, _ -> check(release.await(30, TimeUnit.SECONDS)) }
        val editor = open("/a.txt")

        assertFalse(editor.isSaveEnabled())
        editor.clickSave()
        runFileJobs()
        assertEquals("content", fs.content("/a.txt"))

        release.countDown()
        idleUntil("text") { editor.text() == "content" }
        assertTrue(editor.isSaveEnabled())
    }

    @Test
    fun saveIsOnAgainAfterASuccessfulReload() {
        fs.file("/a.txt", "content")
        fs.onRead = { _, _ -> throw IOException("Network is gone") }
        val editor = open("/a.txt")
        idleUntil("error") { editor.hasError() }
        assertFalse(editor.isSaveEnabled())

        fs.onRead = null
        shadowOf(editor.get()).clickMenuItem(R.id.action_reload)
        idleUntil("text") { editor.text() == "content" }
        assertTrue(editor.isSaveEnabled())
    }

    @Test
    fun anEmptyFileCanBeEditedAndSaved() {
        fs.file("/empty.txt", "")
        val editor = open("/empty.txt")
        idleUntil("save on") { editor.isSaveEnabled() }

        editor.edit().append("new")
        editor.clickSave()
        runFileJobs()
        idleUntil("written") { fs.content("/empty.txt") == "new" }
    }

    @Test
    fun saveIsOffWhileWriting() {
        fs.file("/a.txt", "a")
        val editor = open("/a.txt")
        idleUntil("text") { editor.text() == "a" }
        editor.edit().append("b")

        editor.clickSave()
        assertFalse(editor.isSaveEnabled())
        // A second tap while the write is pending must not start another write.
        editor.clickSave()
        runFileJobs()
        idleUntil("written") { fs.content("/a.txt") == "ab" }
        idleUntil("save on") { editor.isSaveEnabled() }
    }

    private fun open(path: String): ActivityController<TextEditorActivity> {
        val uri = "${fs.path("/").fileSystem.provider().scheme}://$path"
        val intent = Intent(context, TextEditorActivity::class.java)
            .putExtra("${BuildConfig.APPLICATION_ID}.extra.PATH_URI", uri)
        return Robolectric.buildActivity(TextEditorActivity::class.java, intent).setup()
            .also { controller -> closers += { controller.pause().stop().destroy() } }
    }

    private fun ActivityController<TextEditorActivity>.edit(): EditText =
        get().findViewById(R.id.textEdit)

    private fun ActivityController<TextEditorActivity>.text(): String = edit().text.toString()

    private fun ActivityController<TextEditorActivity>.hasError(): Boolean =
        get().findViewById<View>(R.id.errorText).visibility == View.VISIBLE

    private fun ActivityController<TextEditorActivity>.isSaveEnabled(): Boolean =
        shadowOf(get()).optionsMenu.findItem(R.id.action_save).isEnabled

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
