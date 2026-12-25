/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.drawable.ColorDrawable
import android.os.ParcelFileDescriptor
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.SourceResult
import coil.request.Options
import coil.size.Size
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.provider.linux.LinuxFileSystemProvider
import me.zhanghai.android.files.provider.sftp.SftpFileSystemProvider
import me.zhanghai.android.files.provider.sftp.client.Authority
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
 * What a thumbnail fetch of a media file remembers and how much it reads: an audio file known to
 * have no picture is not opened again, a video never is remembered, and a remote audio file is read
 * up to a budget.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioThumbnailFetcherTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val imageLoader = ImageLoader.Builder(context).build()
    private val thumbnailOptions = Options(context, size = Size(256, 256))

    private val retriever = ScriptedRetriever()
    private val provider = object : ThumbnailRetrieverProvider {
        override suspend fun <R> use(readBudget: Long, block: suspend (ThumbnailRetriever) -> R): R {
            retriever.budgets += readBudget
            return block(retriever)
        }
    }

    @Before
    fun setUp() {
        AudioCoverMemo.clear()
    }

    @After
    fun tearDown() {
        AudioCoverMemo.clear()
        imageLoader.shutdown()
    }

    private class ScriptedRetriever : ThumbnailRetriever {
        var setDataSourceCalls = 0
        var frameCalls = 0
        var budgets = mutableListOf<Long>()
        var onSetDataSource: () -> Unit = {}
        var picture: () -> ByteArray? = { null }
        var frame: () -> FetchResult = { DrawableResult(ColorDrawable(0), false, DataSource.DISK) }
        override var isReadBudgetReached = false

        override fun setDataSource(
            path: Path,
            vararg openOptions: OpenOption,
            isCancelled: () -> Boolean
        ) {
            setDataSourceCalls++
            onSetDataSource()
        }

        override val embeddedPicture: ByteArray?
            get() = picture()

        override fun decodeVideoFrame(options: Options): FetchResult {
            frameCalls++
            return frame()
        }
    }

    private fun fetcher(
        name: String,
        options: Options = thumbnailOptions,
        modified: Long = 1L,
        size: Long = 1000L
    ): PathAttributesFetcher =
        PathAttributesFetcher(
            linuxPath(name) to attributes(modified, size), options, imageLoader,
            throwingAppIconFactory(), throwingPdfFactory(),
            readRemoteFilesForThumbnail = { true }
        ).also { it.retrieverProvider = provider }

    private suspend fun fetch(
        name: String,
        options: Options = thumbnailOptions,
        modified: Long = 1L,
        size: Long = 1000L
    ): FetchResult? = fetcher(name, options, modified, size).fetch()

    @Test
    fun anAudioFileWithoutPictureIsOpenedOnlyOnce() = runBlocking {
        assertNull(fetch("b-01.mp3"))
        assertNull(fetch("b-01.mp3"))
        assertNull(fetch("b-01.mp3"))

        assertEquals(1, retriever.setDataSourceCalls)
    }

    @Test
    fun aChangedFileIsReadAgain() = runBlocking {
        fetch("b-02.mp3", modified = 1L, size = 1000L)
        fetch("b-02.mp3", modified = 2L, size = 1000L)
        fetch("b-02.mp3", modified = 2L, size = 1001L)
        fetch("b-02.mp3", modified = 2L, size = 1001L)

        assertEquals(3, retriever.setDataSourceCalls)
    }

    @Test
    fun anotherFileIsNotMistakenForARememberedOne() = runBlocking {
        fetch("b-03.mp3")
        fetch("c-03.mp3")

        assertEquals(2, retriever.setDataSourceCalls)
    }

    @Test
    fun aPictureIsReturnedAndNeverRemembered() = runBlocking {
        retriever.picture = { byteArrayOf(1, 2, 3) }

        assertTrue(fetch("b-04.mp3") is SourceResult)
        assertTrue(fetch("b-04.mp3") is SourceResult)

        assertEquals(2, retriever.setDataSourceCalls)
    }

    @Test
    fun aCancelledReadThatReturnedNullIsNotRemembered() = runBlocking {
        lateinit var job: Job
        retriever.picture = {
            // The cancellation ends the read, which is how the platform ends up with null.
            job.cancel()
            null
        }
        job = launch(start = CoroutineStart.LAZY) { fetch("b-05.mp3") }
        job.start()
        job.join()
        assertTrue(job.isCancelled)

        retriever.picture = { null }
        assertNull(fetch("b-05.mp3"))
        assertNull(fetch("b-05.mp3"))

        assertEquals("first cancelled, second read and remembered", 2, retriever.setDataSourceCalls)
    }

    @Test
    fun aCancellationWhileOpeningIsNotRemembered() = runBlocking {
        lateinit var job: Job
        retriever.onSetDataSource = {
            job.cancel()
            throw IllegalArgumentException("read failed because the request was cancelled")
        }
        job = launch(start = CoroutineStart.LAZY) { fetch("b-06.mp3") }
        job.start()
        job.join()
        assertTrue(job.isCancelled)

        retriever.onSetDataSource = {}
        fetch("b-06.mp3")
        fetch("b-06.mp3")

        assertEquals(2, retriever.setDataSourceCalls)
    }

    @Test
    fun aNetworkFailureIsNotRemembered() = runBlocking {
        retriever.onSetDataSource = { throw IllegalArgumentException(IOException("connection reset")) }
        assertNull(fetch("b-07.mp3"))
        assertNull(fetch("b-07.mp3"))

        assertEquals(2, retriever.setDataSourceCalls)
    }

    @Test
    fun aFailureToReadThePictureIsNotRemembered() = runBlocking {
        retriever.picture = { error("cannot read the tag") }
        assertNull(fetch("b-08.mp3"))
        assertNull(fetch("b-08.mp3"))

        assertEquals(2, retriever.setDataSourceCalls)
    }

    @Test
    fun aReachedBudgetIsRememberedWhereverTheParserFails() = runBlocking {
        // The parser fails in setDataSource because the budget ended its read.
        retriever.onSetDataSource = {
            retriever.isReadBudgetReached = true
            throw IllegalArgumentException("setDataSource failed")
        }
        assertNull(fetch("b-09.mp3"))
        assertNull(fetch("b-09.mp3"))
        assertEquals(1, retriever.setDataSourceCalls)

        // The parser fails in the picture read.
        retriever.onSetDataSource = {}
        retriever.picture = {
            retriever.isReadBudgetReached = true
            error("cannot read the tag")
        }
        assertNull(fetch("b-10.mp3"))
        assertNull(fetch("b-10.mp3"))
        assertEquals(2, retriever.setDataSourceCalls)
    }

    @Test
    fun anAudioThumbnailReadsAtMostTheBudget() = runBlocking {
        fetch("b-11.mp3")

        assertEquals(listOf(AUDIO_THUMBNAIL_READ_BUDGET), retriever.budgets)
        assertEquals(8L * 1024 * 1024, AUDIO_THUMBNAIL_READ_BUDGET)
    }

    @Test
    fun aVideoIsNeverRememberedAndHasNoBudget() = runBlocking {
        assertNotNull(fetch("v-01.mp4"))
        assertNotNull(fetch("v-01.mp4"))

        assertEquals(2, retriever.setDataSourceCalls)
        assertEquals(2, retriever.frameCalls)
        assertEquals(listOf(Long.MAX_VALUE, Long.MAX_VALUE), retriever.budgets)
    }

    @Test
    fun aVideoWhoseFrameFailsIsStillNotRemembered() = runBlocking {
        retriever.frame = { error("no frame") }
        assertNull(fetch("v-02.mp4"))
        assertNull(fetch("v-02.mp4"))

        assertEquals(2, retriever.setDataSourceCalls)
        assertEquals(2, retriever.frameCalls)
    }

    @Test
    fun aRequestThatIsNoThumbnailHasNeitherMemoNorBudget() = runBlocking {
        val original = Options(context)
        fetch("b-12.mp3", options = original)
        fetch("b-12.mp3", options = original)

        assertEquals(2, retriever.setDataSourceCalls)
        assertEquals(listOf(Long.MAX_VALUE, Long.MAX_VALUE), retriever.budgets)
    }

    @Test
    fun theMemoForgetsTheLeastRecentlyUsedKeyBeyondItsCapacity() {
        val keys = (0..512).map { "key-$it" }
        keys.take(512).forEach { AudioCoverMemo.rememberNoPicture(it) }
        // A hit makes key-0 the most recent one, so key-1 is the eldest.
        assertTrue(AudioCoverMemo.hasNoPicture("key-0"))

        AudioCoverMemo.rememberNoPicture(keys.last())

        assertEquals(false, AudioCoverMemo.hasNoPicture("key-1"))
        assertTrue(AudioCoverMemo.hasNoPicture("key-0"))
        assertTrue(AudioCoverMemo.hasNoPicture("key-2"))
        assertTrue(AudioCoverMemo.hasNoPicture("key-511"))
        assertTrue(AudioCoverMemo.hasNoPicture("key-512"))
    }

    @Test
    fun theDebugLogNamesTheMemoAsTheSourceOfARememberedRemoteAudioFile() = runBlocking {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        val originalEnabledSource = DebugLog.enabledSource
        DebugLog.enabledSource = { true }
        try {
            val log = DebugLog.logFile().also { it.clear() }
            val authority = Authority("nas", 22, "user")
            val path = SftpFileSystemProvider.getOrNewFileSystem(authority)
                .getPath("/music/b-13.mp3")
            fun remoteFetcher() =
                PathAttributesFetcher(
                    path to attributes(1L, 1000L), thumbnailOptions, imageLoader,
                    throwingAppIconFactory(), throwingPdfFactory(),
                    readRemoteFilesForThumbnail = { true }
                ).also { it.retrieverProvider = provider }

            assertNull(remoteFetcher().fetch())
            assertNull(remoteFetcher().fetch())
            DebugLog.flush()

            val lines = log.files().joinToString("") { it.readText() }.lines()
                .filter { " thumbnail " in it }
            assertEquals(2, lines.size)
            assertTrue(lines[0], " from=file " in lines[0])
            assertTrue(lines[1], " from=memo " in lines[1])
            assertEquals(1, retriever.setDataSourceCalls)
        } finally {
            DebugLog.enabledSource = originalEnabledSource
        }
    }

    private fun throwingAppIconFactory() =
        object : AppIconFetcher.Factory<Path>(1, context) {
            override fun getApplicationInfo(data: Path): Pair<ApplicationInfo, Closeable?> =
                throw AssertionError("app icon factory should not be used")
        }

    private fun throwingPdfFactory() =
        object : PdfPageFetcher.Factory<Path>() {
            override fun openParcelFileDescriptor(data: Path): ParcelFileDescriptor =
                throw AssertionError("PDF factory should not be used")
        }

    private fun linuxPath(name: String): Path =
        LinuxFileSystemProvider.fileSystem.getPath("/tmp/audio-fetcher/$name")

    private fun attributes(modified: Long, size: Long): BasicFileAttributes =
        Proxy.newProxyInstance(
            BasicFileAttributes::class.java.classLoader,
            arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "lastModifiedTime", "lastAccessTime", "creationTime" ->
                    FileTime.from(modified, TimeUnit.MILLISECONDS)
                "size" -> size
                "isRegularFile" -> true
                "isDirectory", "isSymbolicLink", "isOther" -> false
                "fileKey" -> null
                "toString" -> "attributes"
                else -> throw UnsupportedOperationException("Attributes.${method.name}")
            }
        } as BasicFileAttributes
}
