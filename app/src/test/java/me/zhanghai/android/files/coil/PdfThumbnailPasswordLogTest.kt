/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import android.util.Log
import coil.ImageLoader
import coil.request.Options
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.Closeable
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/**
 * PdfRenderer refuses a password-protected document with a SecurityException. The file list then
 * shows the icon instead of a page. That is expected, but it is still worth one log line, which
 * must not name the file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfThumbnailPasswordLogTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val imageLoader = ImageLoader.Builder(context).build()

    @Before
    fun setUp() {
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        imageLoader.shutdown()
    }

    private fun fetchPdfThumbnailThrowing(error: Throwable) = runBlocking {
        val fetcher = PathAttributesFetcher(
            LinuxFileSystemProvider.fileSystem.getPath("/tmp/secret-report.pdf") to attributes(),
            Options(context),
            imageLoader,
            object : AppIconFetcher.Factory<Path>(1, context) {
                override fun getApplicationInfo(data: Path): Pair<ApplicationInfo, Closeable?> {
                    throw AssertionError("app icon factory should not be used")
                }
            },
            object : PdfPageFetcher.Factory<Path>() {
                override fun openParcelFileDescriptor(data: Path): ParcelFileDescriptor {
                    throw error
                }
            },
            readRemoteFilesForThumbnail = { true }
        )
        fetcher.fetch()
    }

    @Test
    fun aPasswordProtectedPdfFallsBackToTheIconAndLogsWhyWithoutThePath() {
        val result = fetchPdfThumbnailThrowing(SecurityException("Password required"))

        assertNull("the icon is shown instead", result)
        val logs = ShadowLog.getLogsForTag("PathAttributesFetcher")
        assertEquals(logs.toString(), 1, logs.size)
        val log = logs.single()
        assertEquals(Log.INFO, log.type)
        assertTrue(log.msg, "password" in log.msg)
        assertFalse(log.msg, "secret-report" in log.msg)
        assertFalse(log.msg, "/tmp" in log.msg)
    }


    @Test
    fun aSecurityExceptionThatIsNotAboutAPasswordIsNotLoggedAsOne() {
        val result = fetchPdfThumbnailThrowing(SecurityException("Permission denied"))

        assertNull("the icon is shown instead", result)
        val logs = ShadowLog.getLogsForTag("PathAttributesFetcher")
        assertEquals(logs.toString(), 1, logs.size)
        val log = logs.single()
        assertEquals(Log.INFO, log.type)
        assertFalse(log.msg, "password" in log.msg)
        assertFalse(log.msg, "secret-report" in log.msg)
    }

    private fun attributes(): BasicFileAttributes =
        Proxy.newProxyInstance(
            BasicFileAttributes::class.java.classLoader,
            arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "lastModifiedTime", "lastAccessTime", "creationTime" ->
                    FileTime.from(0, TimeUnit.MILLISECONDS)
                "size" -> 1L
                "isRegularFile" -> true
                "isDirectory", "isSymbolicLink", "isOther" -> false
                "fileKey" -> null
                "toString" -> "attributes"
                else -> throw UnsupportedOperationException("Attributes.${method.name}")
            }
        } as BasicFileAttributes
}
