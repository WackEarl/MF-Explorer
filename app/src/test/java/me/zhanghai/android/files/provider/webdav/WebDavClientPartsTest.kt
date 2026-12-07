/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import at.bitfire.dav4jvm.exception.ConflictException
import at.bitfire.dav4jvm.exception.DavException
import at.bitfire.dav4jvm.exception.ForbiddenException
import at.bitfire.dav4jvm.exception.HttpException
import at.bitfire.dav4jvm.exception.NotFoundException
import at.bitfire.dav4jvm.exception.UnauthorizedException
import java8.nio.file.AccessDeniedException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.NoSuchFileException
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.MemoryCookieJar
import me.zhanghai.android.files.provider.webdav.client.Protocol
import me.zhanghai.android.files.provider.webdav.client.toDavException
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class WebDavClientPartsTest {
    @Test
    fun httpErrorsMapToFileSystemExceptions() {
        fun map(e: DavException) = e.toFileSystemException("file").javaClass
        assertEquals(AccessDeniedException::class.java, map(UnauthorizedException("401")))
        assertEquals(AccessDeniedException::class.java, map(ForbiddenException("403")))
        assertEquals(NoSuchFileException::class.java, map(NotFoundException("404")))
        assertEquals(FileAlreadyExistsException::class.java, map(ConflictException("409")))
        assertEquals(FileSystemException::class.java, map(HttpException(500, "500")))
    }

    @Test
    fun anHttpErrorStaysTheCauseOfTheMappedException() {
        val e = NotFoundException("404 Not Found")
        val mapped = e.toFileSystemException("file", "other")

        assertEquals("other", mapped.otherFile)
        assertSame(e, mapped.cause)
    }

    @Test
    fun anIoErrorIsAPlainFileSystemExceptionCausedByTheIoError() {
        val io = IOException("Connection reset")
        val mapped = io.toDavException().toFileSystemException("file")

        assertEquals(FileSystemException::class.java, mapped.javaClass)
        assertEquals("Connection reset", mapped.reason)
        assertSame(io, mapped.cause)
    }

    @Test
    fun protocolsHaveTheirSchemesAndPorts() {
        assertEquals(listOf("dav", "davs"), Protocol.SCHEMES)
        assertEquals("http", Protocol.DAV.httpScheme)
        assertEquals(80, Protocol.DAV.defaultPort)
        assertEquals("https", Protocol.DAVS.httpScheme)
        assertEquals(443, Protocol.DAVS.defaultPort)
        assertSame(Protocol.DAVS, Protocol.fromScheme("davs"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun anUnknownSchemeIsRejected() {
        Protocol.fromScheme("https")
    }

    @Test
    fun theAuthorityLeavesOutTheDefaultPortAndAnEmptyUser() {
        assertEquals("nas.example", Authority(Protocol.DAVS, "nas.example", 443, "").toString())
        assertEquals(
            "user@nas.example:8443", Authority(Protocol.DAVS, "nas.example", 8443, "user").toString()
        )
        assertEquals("nas.example:443", Authority(Protocol.DAV, "nas.example", 443, "").toString())
    }

    @Test
    fun theCookieJarKeepsTheNewestCookieAndDropsExpiredOnes() {
        val url = "https://nas.example/dav/".toHttpUrl()
        val jar = MemoryCookieJar()
        fun cookie(name: String, value: String, expiresAt: Long) = Cookie.Builder()
            .domain("nas.example").path("/").name(name).value(value).expiresAt(expiresAt).build()
        val later = System.currentTimeMillis() + 60_000

        jar.saveFromResponse(url, listOf(cookie("session", "old", later)))
        jar.saveFromResponse(url, listOf(cookie("session", "new", later)))
        jar.saveFromResponse(url, listOf(cookie("gone", "x", 1)))

        val cookies = jar.loadForRequest(url)
        assertEquals(listOf("session=new"), cookies.map { "${it.name}=${it.value}" })
        assertTrue(jar.loadForRequest("https://other.example/".toHttpUrl()).isEmpty())
    }
}
