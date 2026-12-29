/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.net.Uri
import androidx.media3.datasource.DataSpec
import java8.nio.file.OpenOption
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.ftp.createFtpRootPath
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import me.zhanghai.android.files.provider.nfs.thumbnailOpenOptions
import me.zhanghai.android.files.provider.nfs.viewerOpenOptions
import me.zhanghai.android.files.viewer.image.newInputStreamAt
import me.zhanghai.android.files.viewer.media.PathDataSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol

/** Which read mode and block size each way of opening an NFS file ends up with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NfsReadModeTest {
    private val nfs = ClientSessionTest.FakeNfs()

    // Client refuses I/O on the main thread, which is the test thread under Robolectric.
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var authority: Authority
    private lateinit var file: NfsPath

    @Before
    fun setUp() {
        // Robolectric does not start AppProvider, which sets it in the app.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        Client.nfsForTest = nfs
        authority = Authority(
            "nas.example", Authority.PORTMAPPER, "/export/${System.nanoTime()}",
            Authority.DEFAULT_UID, Authority.DEFAULT_GID
        )
        Client.pin(authority)
        file = authority.createNfsRootPath().resolve("a.jpg") as NfsPath
    }

    @After
    fun tearDown() {
        Client.unpin(authority)
        io.shutdownNow()
        Client.nfsForTest = null
    }

    private fun <T> onIo(block: () -> T): T =
        try {
            io.submit(block).get(10, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    /** Mode and length of the first READ of a channel opened with [options]. */
    private fun readWith(vararg options: OpenOption): Pair<Int, Int> = onIo {
        file.newByteChannel(*options).use { it.read(ByteBuffer.allocate(16)) }
        nfs.reads.first()
    }

    @Test
    fun noOptionReadsInBulk() {
        assertEquals(1 to MIB, readWith())
    }

    @Test
    fun viewerOptionsReadInViewerMode() {
        assertEquals(2 to BLOCK, readWith(*file.viewerOpenOptions))
    }

    @Test
    fun thumbnailOptionsReadOutsideThePipeline() {
        assertEquals(0 to BLOCK, readWith(*file.thumbnailOpenOptions))
    }

    @Test
    fun thumbnailOptionsWinOverViewerOptions() {
        assertEquals(0 to BLOCK, readWith(*file.viewerOpenOptions, *file.thumbnailOpenOptions))
    }

    @Test
    fun viewerStreamFromTheStartReadsInViewerMode() {
        onIo { file.newInputStreamAt(0).use { it.read(ByteArray(16)) } }
        assertEquals(2 to BLOCK, nfs.reads.first())
    }

    @Test
    fun viewerStreamFromAnOffsetReadsInViewerMode() {
        onIo { file.newInputStreamAt(300_000).use { it.read(ByteArray(16)) } }
        val (mode, length) = nfs.reads.first()
        assertEquals(2, mode)
        assertTrue("$length", length <= BLOCK)
    }

    @Test
    fun playerDataSourceReadsInViewerMode() {
        // open() asks for the size: status, mode, size and the other fields of NfsStat.
        nfs.fstatValues = LongArray(11).also { it[2] = MIB.toLong() }
        onIo {
            val dataSource = PathDataSource.Factory(file).createDataSource()
            dataSource.open(DataSpec(Uri.EMPTY))
            dataSource.read(ByteArray(16), 0, 16)
            dataSource.close()
        }
        assertEquals(2 to BLOCK, nfs.reads.first())
    }

    @Test
    fun viewerOptionsAreEmptyOutsideNfs() {
        val path: Path = FtpAuthority(
            FtpProtocol.FTP, "nas.example", FtpProtocol.FTP.defaultPort, "u",
            FtpAuthority.DEFAULT_MODE, FtpAuthority.DEFAULT_ENCODING
        ).createFtpRootPath()
        assertEquals(0, path.viewerOpenOptions.size)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val BLOCK = 256 * 1024
    }
}
