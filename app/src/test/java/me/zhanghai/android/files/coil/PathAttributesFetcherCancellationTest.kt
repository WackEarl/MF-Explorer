/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import coil.ImageLoader
import coil.request.Options
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.Closeable
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/**
 * A cancelled thumbnail load must not be swallowed by the broad catches in
 * [PathAttributesFetcher] and treated as a failed fetch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PathAttributesFetcherCancellationTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val imageLoader = ImageLoader.Builder(context).build()

    @After
    fun tearDown() {
        imageLoader.shutdown()
    }

    @Test
    fun aCancelledAppIconLoadIsRethrown() = runBlocking {
        val fetcher = pathAttributesFetcher(
            "app.apk",
            appIconFactory = throwingAppIconFactory(CancellationException("scrolled away"))
        )

        val job = launch { fetcher.fetch() }
        job.join()

        assertTrue(
            "cancelled app icon load was treated as a failed fetch",
            job.isCancelled
        )
    }

    @Test
    fun aCancelledPdfLoadIsRethrown() = runBlocking {
        val fetcher = pathAttributesFetcher(
            "file.pdf",
            pdfFactory = throwingPdfFactory(CancellationException("scrolled away"))
        )

        val job = launch { fetcher.fetch() }
        job.join()

        assertTrue(
            "cancelled PDF load was treated as a failed fetch",
            job.isCancelled
        )
    }

    @Test
    fun anOrdinaryAppIconFailureIsStillSwallowed() = runBlocking {
        val fetcher = pathAttributesFetcher(
            "app.apk",
            appIconFactory = throwingAppIconFactory(IOException("bad apk"))
        )

        assertNull(fetcher.fetch())
    }

    @Test
    fun anOrdinaryPdfFailureIsStillSwallowed() = runBlocking {
        val fetcher = pathAttributesFetcher(
            "file.pdf",
            pdfFactory = throwingPdfFactory(IOException("bad pdf"))
        )

        assertNull(fetcher.fetch())
    }

    private fun pathAttributesFetcher(
        name: String,
        appIconFactory: AppIconFetcher.Factory<Path> = throwingAppIconFactory(
            AssertionError("app icon factory should not be used")
        ),
        pdfFactory: PdfPageFetcher.Factory<Path> = throwingPdfFactory(
            AssertionError("PDF factory should not be used")
        )
    ): PathAttributesFetcher =
        PathAttributesFetcher(
            linuxPath(name) to attributes(),
            Options(context),
            imageLoader,
            appIconFactory,
            pdfFactory,
            readRemoteFilesForThumbnail = { true }
        )

    private fun throwingAppIconFactory(error: Throwable) =
        object : AppIconFetcher.Factory<Path>(1, context) {
            override fun getApplicationInfo(data: Path): Pair<ApplicationInfo, Closeable?> {
                throw error
            }
        }

    private fun throwingPdfFactory(error: Throwable) =
        object : PdfPageFetcher.Factory<Path>() {
            override fun openParcelFileDescriptor(data: Path): ParcelFileDescriptor {
                throw error
            }
        }

    private fun linuxPath(name: String): Path =
        LinuxFileSystemProvider.fileSystem.getPath("/tmp/$name")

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
