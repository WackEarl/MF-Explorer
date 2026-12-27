/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider

import at.bitfire.dav4jvm.Response
import com.hierynomus.msdtyp.FileTime
import com.hierynomus.msfscc.fileinformation.FileIdFullDirectoryInformation
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.OmittedEntries
import me.zhanghai.android.files.provider.common.asByteStringListPath
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.ftp.client.Mode
import me.zhanghai.android.files.provider.ftp.createFtpRootPath
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import me.zhanghai.android.files.provider.sftp.createSftpRootPath
import me.zhanghai.android.files.provider.smb.createSmbRootPath
import me.zhanghai.android.files.provider.webdav.createWebDavRootPath
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.PathComponents
import net.schmizz.sshj.sftp.RemoteResourceInfo
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.apache.commons.net.ftp.FTPFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Client as FtpClient
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.nfs.client.Authority as NfsAuthority
import me.zhanghai.android.files.provider.nfs.client.Client as NfsClient
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.Client as SftpClient
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.smb.client.Client as SmbClient
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol

/** The network providers turn the entries of a listing into paths, without a server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DirectoryListingNamesTest {
    private fun directory(root: Path): ByteStringListPath<*> =
        root.asByteStringListPath().resolve("folder".toByteString())

    private val ftpDirectory = directory(
        FtpAuthority(FtpProtocol.FTP, HOST, FTP_PORT, "u", Mode.PASSIVE, "UTF-8")
            .createFtpRootPath()
    )
    private val sftpDirectory =
        directory(SftpAuthority(HOST, SftpAuthority.DEFAULT_PORT, "u").createSftpRootPath())
    private val webDavDirectory = directory(
        WebDavAuthority(WebDavProtocol.DAVS, HOST, WebDavProtocol.DAVS.defaultPort, "u")
            .createWebDavRootPath()
    )
    private val smbRoot =
        SmbAuthority(HOST, SmbAuthority.DEFAULT_PORT, "u", null).createSmbRootPath()
    private val nfsDirectory =
        directory(NfsAuthority(HOST, 0, "/export", 0, 0).createNfsRootPath()) as NfsPath

    private fun listFtp(names: List<String>): List<Any> =
        FtpClient.resolveListedFiles(
            ftpDirectory as FtpClient.Path,
            names.map { FTPFile().apply { name = it } }.toTypedArray()
        )

    private fun listSftp(names: List<String>): List<Any> =
        SftpClient.resolveListedFiles(
            sftpDirectory as SftpClient.Path,
            names.map {
                RemoteResourceInfo(PathComponents("/folder", it, "/"), FileAttributes.EMPTY)
            }
        )

    /** Takes the encoded last segment of each address. */
    private fun listWebDav(segments: List<String>): List<Any> =
        WebDavClient.resolveListedMembers(
            webDavDirectory as WebDavClient.Path,
            segments.map {
                val url = "https://$HOST/folder/".toHttpUrl()
                val href = url.newBuilder().addEncodedPathSegment(it).build()
                Response(url, href, null, emptyList(), null, null)
            }
        )

    private fun listSmb(names: List<String>): List<Any> {
        val constructor = FileIdFullDirectoryInformation::class.java.declaredConstructors.single()
            .apply { isAccessible = true }
        val time = FileTime(0)
        val files = names.map {
            constructor.newInstance(
                0L, 0L, it, time, time, time, time, 0L, 0L, 0L, 0L, 0L
            ) as FileIdFullDirectoryInformation
        }
        return SmbClient.resolveListedFiles(
            directory(smbRoot) as SmbClient.Path, files.asSequence()
        ).toList()
    }

    private fun listSmbShares(names: List<String>): List<Any> =
        SmbClient.resolveListedShares(smbRoot as SmbClient.Path, names)

    private fun listNfs(names: List<String>): List<Any> =
        NfsClient.resolveListedNames(nfsDirectory, names.map { it.toByteArray() }, emptyList())

    private fun assertListed(directory: ByteStringListPath<*>, list: (List<String>) -> List<Any>) {
        assertEquals(
            (VALID_NAMES).map { directory.resolve(it.toByteString()) },
            list(listOf(VALID_NAMES[0], INVALID_NAME, VALID_NAMES[1], INVALID_NAME, VALID_NAMES[2]))
        )
        assertTrue("an entry is missing", directory in OmittedEntries)
        assertEquals(VALID_NAMES.size, list(VALID_NAMES).size)
        assertFalse("no entry is missing", directory in OmittedEntries)
    }

    @Test
    fun ftp() {
        assertListed(ftpDirectory, ::listFtp)
    }

    @Test
    fun sftp() {
        assertListed(sftpDirectory, ::listSftp)
    }

    @Test
    fun webDav() {
        val paths = listWebDav(listOf("one.txt", "a%2Fb", "two%20words"))

        assertEquals(
            listOf("one.txt", "two words").map { webDavDirectory.resolve(it.toByteString()) }, paths
        )
        assertTrue(webDavDirectory in OmittedEntries)
        listWebDav(listOf("one.txt"))
        assertFalse(webDavDirectory in OmittedEntries)
    }

    @Test
    fun smb() {
        assertListed(directory(smbRoot), ::listSmb)
        assertEquals(1, listSmb(listOf("a\\b", "one.txt")).size)
    }

    @Test
    fun smbShares() {
        assertListed(smbRoot.asByteStringListPath(), ::listSmbShares)
        assertEquals(1, listSmbShares(listOf("a\\b", "share")).size)
    }

    @Test
    fun nfs() {
        assertListed(nfsDirectory, ::listNfs)
    }

    @Test
    fun nfsKeepsBytesAndAttributesWithTheirName() {
        val bytes = byteArrayOf(0x61, 0xFF.toByte(), 0x62)
        fun stat(size: Long) = LongArray(16).also {
            it[1] = 1
            it[2] = size
        }
        val stats = listOf(stat(1), stat(2), longArrayOf())

        val paths = NfsClient.resolveListedNames(
            nfsDirectory, listOf(INVALID_NAME.toByteArray(), bytes, "c".toByteArray()), stats
        )

        assertEquals(2, paths.size)
        assertArrayEquals(bytes, paths[0].fileNameByteString!!.toBytes())
        assertEquals(directory(nfsDirectory.root!!).resolve(ByteString.takeBytes(bytes)), paths[0])
        assertEquals(2L, paths[0].takeListedStat()!!.size)
        assertNull(paths[1].takeListedStat())
    }

    /** Many servers list the directory itself and its parent. Nothing is missing then. */
    @Test
    fun theDirectoryItselfAndItsParentAreNotMissing() {
        assertEquals(1, listFtp(listOf(".", "..", "one.txt")).size)
        assertFalse(ftpDirectory in OmittedEntries)
        assertEquals(1, listSmb(listOf(".", "..", "one.txt")).size)
        assertFalse(directory(smbRoot) in OmittedEntries)
    }

    @Test
    fun aListingIsLoggedOnceWithoutNames() {
        ShadowLog.clear()

        listFtp(listOf(INVALID_NAME, "one.txt", INVALID_NAME))

        val messages = ShadowLog.getLogs().map { it.msg }.filter { "invalid name" in it }
        assertEquals(1, messages.size)
        for (text in listOf(INVALID_NAME, "folder", HOST)) {
            assertFalse(messages.single(), text in messages.single())
        }
    }

    private companion object {
        const val HOST = "192.0.2.1"
        const val FTP_PORT = 21
        const val INVALID_NAME = "a/b"
        val VALID_NAMES = listOf("one.txt", "..B\u00e4ume 1", ".x")
    }
}
