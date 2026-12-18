/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import me.zhanghai.android.files.ftpserver.ProviderFtpFile
import org.apache.ftpserver.ftplet.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper

/** Regression tests for the review findings T-1, T-3, T-4, T-5 and T-10 of PR #164. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashReviewJobsAndFtpTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var base: File

    private val user = Proxy.newProxyInstance(
        User::class.java.classLoader, arrayOf(User::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "getHomeDirectory" -> "file:///"
            "authorize" -> args!![0]
            "getName" -> "user"
            "toString" -> "user"
            "hashCode" -> 1
            "equals" -> proxy === args!![0]
            else -> null
        }
    } as User

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        base = folder.newFolder("storage")
        File(base, ".mfexplorer-trash/id1").mkdirs()
        File(base, ".mfexplorer-trash/id1/trashed.jpg").writeText("x")
        File(base, "photo.jpg").writeText("x")
    }

    private fun ftp(relative: String): ProviderFtpFile {
        val fs = JvmTestFileSystem(base, "jvmftp")
        return ProviderFtpFile(fs.path(relative), fs.path(relative), user)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    // T-3

    @Test
    fun ftpClientsCannotDeleteWriteRenameOrReadAnythingInTheTrash() {
        val trash = ftp("/.mfexplorer-trash")
        val container = ftp("/.mfexplorer-trash/id1")
        val inside = ftp("/.mfexplorer-trash/id1/trashed.jpg")
        val newFile = ftp("/.mfexplorer-trash/id1/new.txt")

        assertFalse(trash.isRemovable)
        assertFalse(container.isRemovable)
        assertFalse(inside.isRemovable)
        assertFalse(inside.isWritable)
        assertFalse(newFile.isWritable)
        assertFalse(inside.isReadable)
        assertFalse(inside.isFile)

        assertFalse("DELE", inside.delete())
        assertFalse("RMD", container.delete())
        assertFalse("MKD", ftp("/.mfexplorer-trash/id2").mkdir())
        assertFalse("RNFR", inside.move(ftp("/moved.jpg")))
        assertFalse("RNTO into the trash", ftp("/photo.jpg").move(newFile))
        var refused = false
        try {
            newFile.createOutputStream(0).close()
        } catch (e: IOException) {
            refused = true
        }
        assertTrue("STOR", refused)
        refused = false
        try {
            inside.createInputStream(0).close()
        } catch (e: IOException) {
            refused = true
        }
        assertTrue("RETR", refused)
        assertFalse(inside.setLastModified(0))

        assertTrue(File(base, ".mfexplorer-trash/id1/trashed.jpg").isFile)
        assertFalse(File(base, ".mfexplorer-trash/id1/new.txt").exists())
        assertFalse(File(base, ".mfexplorer-trash/id2").exists())
        assertTrue(File(base, "photo.jpg").isFile)
        assertFalse(File(base, "moved.jpg").exists())
    }

    // Guard: protecting the trash (T-3) must not restrict normal files.
    @Test
    fun ftpClientsCanStillChangeNormalFiles() {
        val photo = ftp("/photo.jpg")

        assertTrue(photo.isRemovable)
        assertTrue(photo.isReadable)
        photo.createOutputStream(0).use { it.write("y".toByteArray()) }
        assertEquals("y", File(base, "photo.jpg").readText())
        assertTrue(photo.delete())
    }

    // T-5

    @Test
    fun moveResultsAreOnlyKeptForPathsAViewerWaitsFor() {
        val fs = JvmTestFileSystem(base)
        val viewed = fs.path("/photo.jpg")
        val fromList = fs.path("/other.jpg")

        TrashMoveResults.onFinished(listOf(fromList))
        idle()
        assertFalse("nothing waits for it", TrashMoveResults.takeFinished(fromList))

        TrashMoveResults.expect(viewed)
        TrashMoveResults.onFinished(listOf(viewed, fromList))
        idle()
        assertTrue(TrashMoveResults.takeFinished(viewed))
        assertFalse(TrashMoveResults.takeFinished(fromList))
        assertFalse("taken once", TrashMoveResults.takeFinished(viewed))
    }

    @Test
    fun moveResultsThatAreNeverTakenAreDroppedWhenTheViewerStopsWaiting() {
        val fs = JvmTestFileSystem(base)
        val viewed = fs.path("/photo.jpg")

        TrashMoveResults.expect(viewed)
        TrashMoveResults.onFinished(listOf(viewed))
        idle()
        TrashMoveResults.forget(listOf(viewed))

        assertFalse(TrashMoveResults.takeFinished(viewed))
    }

    // T-4

    @Test
    fun theTrashViewIsToldWhenARestoreOrDeleteJobEnds() {
        var reloads = 0
        val listener: () -> Unit = { reloads++ }
        TrashJobCompletions.addListener(listener)
        try {
            TrashJobCompletions.onFinished()
            assertEquals("delivered on the main thread", 0, reloads)
            idle()
            assertEquals(1, reloads)
        } finally {
            TrashJobCompletions.removeListener(listener)
        }
        TrashJobCompletions.onFinished()
        idle()
        assertEquals(1, reloads)
    }

    // T-1

    @Test
    fun restoringAFileOverAFolderOrAFolderOverAFileIsATypeConflict() {
        assertTrue(isRestoreTypeConflict(sourceIsDirectory = false, targetIsDirectory = true))
        assertTrue(isRestoreTypeConflict(sourceIsDirectory = true, targetIsDirectory = false))
        assertFalse(isRestoreTypeConflict(sourceIsDirectory = false, targetIsDirectory = false))
        assertFalse(isRestoreTypeConflict(sourceIsDirectory = true, targetIsDirectory = true))
    }
}
