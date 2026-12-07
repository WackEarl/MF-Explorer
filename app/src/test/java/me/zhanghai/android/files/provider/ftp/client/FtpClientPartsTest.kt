/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.AccessDeniedException
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.common.InvalidFileNameException
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FtpClientPartsTest {
    private fun map(replyCode: Int): FileSystemException =
        NegativeReplyCodeException(replyCode, "$replyCode reply").toFileSystemException("file")

    @Test
    fun negativeRepliesMapToFileSystemExceptions() {
        assertTrue(map(FTPReply.NOT_LOGGED_IN) is AccessDeniedException)
        assertTrue(map(FTPReply.NEED_ACCOUNT_FOR_STORING_FILES) is AccessDeniedException)
        assertTrue(map(FTPReply.FILE_UNAVAILABLE) is NoSuchFileException)
        assertTrue(map(FTPReply.FILE_NAME_NOT_ALLOWED) is InvalidFileNameException)
        val other = map(FTPReply.SERVICE_NOT_AVAILABLE)
        assertEquals(FileSystemException::class.java, other.javaClass)
    }

    @Test
    fun aMappedExceptionKeepsTheReplyAndItsCause() {
        val reply = NegativeReplyCodeException(FTPReply.FILE_UNAVAILABLE, "550 No such file")
        val mapped = reply.toFileSystemException("file", "other")

        assertEquals("file", mapped.file)
        assertEquals("other", mapped.otherFile)
        assertEquals("550 No such file", mapped.reason)
        assertSame(reply, mapped.cause)
    }

    @Test
    fun protocolsHaveTheirSchemesAndPorts() {
        assertEquals(listOf("ftp", "ftps", "ftpes"), Protocol.SCHEMES)
        assertEquals(21, Protocol.FTP.defaultPort)
        assertEquals(990, Protocol.FTPS.defaultPort)
        assertEquals(21, Protocol.FTPES.defaultPort)
        assertSame(Protocol.FTPES, Protocol.fromScheme("ftpes"))
        assertTrue(Protocol.FTPS.createClient() is FTPSClient)
        assertTrue(Protocol.FTP.createClient() !is FTPSClient)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anUnknownSchemeIsRejected() {
        Protocol.fromScheme("sftp")
    }

    @Test
    fun theAuthorityLeavesOutTheDefaultPortAndAnEmptyUser() {
        fun authority(protocol: Protocol, port: Int, username: String) = Authority(
            protocol, "nas.example", port, username, Authority.DEFAULT_MODE,
            Authority.DEFAULT_ENCODING
        )
        assertEquals("nas.example", authority(Protocol.FTP, 21, "").toString())
        assertEquals("user@nas.example:2121", authority(Protocol.FTP, 2121, "user").toString())
        assertEquals("nas.example:21", authority(Protocol.FTPS, 21, "").toString())
        assertEquals("nas.example", authority(Protocol.FTPS, 990, "").toString())
    }
}
