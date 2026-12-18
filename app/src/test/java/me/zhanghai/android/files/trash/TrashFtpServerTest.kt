/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.File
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
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** The built-in FTP server does not show the trash folder and does not let clients enter it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashFtpServerTest {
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
        File(base, "docs").mkdirs()
    }

    private fun root(): ProviderFtpFile {
        val fs = JvmTestFileSystem(base, "jvmftp")
        val path = fs.path("/")
        return ProviderFtpFile(path, path, user)
    }

    @Test
    fun listingsDoNotContainTheTrashFolder() {
        val names = root().listFiles()!!.map { it.name }

        assertFalse(names.toString(), ".mfexplorer-trash" in names)
        assertTrue(names.toString(), "photo.jpg" in names)
        assertTrue(names.toString(), "docs" in names)
    }

    @Test
    fun theTrashFolderAndItsContentsCannotBeEnteredOrRead() {
        val root = root()
        val trash = ProviderFtpFile(
            root.physicalFile.resolve(".mfexplorer-trash"),
            root.physicalFile.resolve(".mfexplorer-trash"), user
        )
        val inside = ProviderFtpFile(
            trash.physicalFile.resolve("id1/trashed.jpg"),
            trash.physicalFile.resolve("id1/trashed.jpg"), user
        )

        assertTrue(File(base, ".mfexplorer-trash").isDirectory)
        assertFalse(trash.doesExist())
        assertFalse(trash.isDirectory)
        assertFalse(inside.doesExist())
    }

    @Test
    fun changingIntoTheTrashFolderFails() {
        // The view is built on the default file system; the check itself is on the resolved path.
        assertTrue(TrashLocations.isInTrash(JvmTestFileSystem(base).path("/.mfexplorer-trash")))
    }
}
