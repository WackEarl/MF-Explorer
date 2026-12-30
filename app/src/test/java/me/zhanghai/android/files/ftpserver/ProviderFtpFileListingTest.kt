/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import java8.nio.file.DirectoryIteratorException
import me.zhanghai.android.files.testing.TestFileSystem
import org.apache.ftpserver.ftplet.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy

/** Listing a folder over the built-in FTP server releases the folder again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProviderFtpFileListingTest {
    private val fileSystem = TestFileSystem("ftplisting")

    private val user = Proxy.newProxyInstance(
        User::class.java.classLoader, arrayOf(User::class.java)
    ) { _, _, _ -> null } as User

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        fileSystem.file("/a.txt", "a")
        fileSystem.file("/b.txt", "b")
    }

    private fun root(): ProviderFtpFile =
        ProviderFtpFile(fileSystem.path("/"), fileSystem.path("/"), user)

    @Test
    fun everyListingIsClosed() {
        val root = root()

        repeat(1000) {
            assertEquals(2, root.listFiles()!!.size)
            assertEquals(0, fileSystem.openListings)
        }
    }

    @Test
    fun aFailureWhileReadingTheListingReturnsNullAndClosesIt() {
        fileSystem.onListEntry = { throw DirectoryIteratorException(IOException("broken")) }

        assertNull(root().listFiles())
        assertEquals(0, fileSystem.openListings)
    }
}
