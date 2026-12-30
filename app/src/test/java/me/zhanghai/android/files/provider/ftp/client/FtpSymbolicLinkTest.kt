/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.LinkOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.readAttributes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpSymbolicLinkTest {
    private val server = FakeFtpServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server.hasMlst = false
        server.files["/d/a"] = "old".toByteArray()
        server.files["/e/a"] = "other".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun attributes(vararg options: LinkOption): BasicFileAttributes =
        server.path("/d/b").readAttributes(BasicFileAttributes::class.java, *options)

    @Test
    fun aRelativeTargetIsInTheDirectoryOfTheLink() {
        server.symbolicLinks["/d/b"] = "a"

        assertEquals(3L, attributes().size())
    }

    @Test
    fun aRelativeTargetMayLeaveTheDirectoryOfTheLink() {
        server.symbolicLinks["/d/b"] = "../e/a"

        assertEquals(5L, attributes().size())
    }

    @Test
    fun anAbsoluteTargetStaysAsItIs() {
        server.symbolicLinks["/d/b"] = "/e/a"

        assertEquals(5L, attributes().size())
    }

    @Test
    fun theLinkItselfIsReturnedWithoutFollowingIt() {
        server.symbolicLinks["/d/b"] = "a"

        assertTrue(attributes(LinkOption.NOFOLLOW_LINKS).isSymbolicLink)
    }
}
