/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.decode.DataSource
import coil.disk.DiskCache
import coil.intercept.Interceptor
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.Size
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Architecture review B-2: every remote thumbnail started its disk cache write in GlobalScope on
 * Dispatchers.IO. The writes now run in a scope of the interceptor with limited parallelism.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteImageDiskCacheWriteLimitTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var directory: File
    private lateinit var diskCache: DiskCache

    @Before
    fun setUp() {
        directory = Files.createTempDirectory("thumbnail-cache").toFile()
        diskCache = DiskCache.Builder().directory(directory).maxSizeBytes(10L * 1024 * 1024)
            .build()
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun remotePath(name: String): Path =
        Proxy.newProxyInstance(
            Path::class.java.classLoader, arrayOf(Path::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "toString" -> "nfs://192.0.2.1/export/" + name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError("Remote file touched: " + method.name)
            }
        } as Path

    private fun attributes(): BasicFileAttributes =
        Proxy.newProxyInstance(
            BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "lastModifiedTime" -> FileTime.from(1000L, TimeUnit.MILLISECONDS)
                "size" -> 10L
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BasicFileAttributes

    private val active = AtomicInteger()
    private val peak = AtomicInteger()
    private val opened = CountDownLatch(6)
    private val release = CountDownLatch(1)

    /** Counts how many writes are inside the disk cache at the same time. */
    private fun countingDiskCache(): DiskCache =
        Proxy.newProxyInstance(
            DiskCache::class.java.classLoader, arrayOf(DiskCache::class.java)
        ) { _, method, args ->
            if (method.name == "openEditor") {
                val now = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, now) }
                opened.countDown()
                release.await(10, TimeUnit.SECONDS)
                active.decrementAndGet()
            }
            method.invoke(diskCache, *(args ?: emptyArray()))
        } as DiskCache

    private fun chain(name: String): Interceptor.Chain {
        val request = ImageRequest.Builder(context)
            .data(remotePath(name) to attributes())
            .size(200, 150)
            .build()
        val result = SuccessResult(
            BitmapDrawable(
                context.resources, Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            ),
            request, DataSource.NETWORK
        )
        return object : Interceptor.Chain {
            override val request: ImageRequest = request
            override val size: Size = Size(200, 150)
            override fun withRequest(request: ImageRequest): Interceptor.Chain = this
            override fun withSize(size: Size): Interceptor.Chain = this
            override suspend fun proceed(request: ImageRequest): ImageResult = result
        }
    }

    @Test
    fun atMostTwoThumbnailsAreWrittenAtTheSameTime() = runBlocking {
        val cache = countingDiskCache()
        val interceptor = RemoteImageDiskCacheInterceptor({ cache }, { true })
        repeat(6) { interceptor.intercept(chain("file" + it + ".jpg")) }

        // Give the writes time to pile up; with the limit only two reach the disk cache.
        opened.await(2, TimeUnit.SECONDS)
        val peakWhileBlocked = peak.get()
        release.countDown()

        assertTrue("no thumbnail was written", opened.count < 6)
        assertEquals("writes running at the same time", 2, peakWhileBlocked)
    }
}
