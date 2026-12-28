/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.readAttributes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** Only a file that is really missing may be reported as such, or it gets replaced unasked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpFileLookupTest {
    private val server = FakeFtpServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server.files["/d/a.txt"] = "old".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun lookUp(path: Path): BasicFileAttributes =
        path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)

    @Test
    fun aNameThatIsNotListedDoesNotExistWithoutMlst() {
        server.hasMlst = false

        assertThrows(NoSuchFileException::class.java) { lookUp(server.path("/d/new.txt")) }
    }

    @Test
    fun aListedNameHasAttributesWithoutMlst() {
        server.hasMlst = false

        assertEquals(3L, lookUp(server.path("/d/a.txt")).size())
    }

    @Test
    fun aRefusedListDoesNotSayThatTheFileIsMissing() {
        server.hasMlst = false
        server.listReply = "450 Try again later"

        val failure = assertThrows(IOException::class.java) { lookUp(server.path("/d/a.txt")) }

        assertFalse(failure.toString(), failure is NoSuchFileException)
    }

    @Test
    fun aNameThatMlstRefusesAndTheListingLacksDoesNotExist() {
        server.mlstReply = listOf(INVALID_PATHNAME)

        assertThrows(NoSuchFileException::class.java) { lookUp(server.path("/d/new.txt")) }
    }

    @Test
    fun aListedNameThatMlstRefusesHasAttributes() {
        server.mlstReply = listOf(INVALID_PATHNAME)

        assertEquals(3L, lookUp(server.path("/d/a.txt")).size())
    }

    @Test
    fun aRefusedListingAfterMlstDoesNotSayThatTheFileIsMissing() {
        server.mlstReply = listOf(INVALID_PATHNAME)
        server.listReply = "450 Try again later"

        assertFailsButNotAsMissing(server.path("/d/new.txt"))
    }

    @Test
    fun aDotFileThatIsNotListedMayStillExist() {
        server.mlstReply = listOf(INVALID_PATHNAME)

        assertFailsButNotAsMissing(server.path("/d/.hidden"))
    }

    @Test
    fun anotherMlstRefusalIsNotCheckedAgainstTheListing() {
        server.mlstReply = listOf("450 Try again later")

        assertFailsButNotAsMissing(server.path("/d/new.txt"))
        assertFalse(server.commands.toString(), server.commands.any { it.startsWith("MLSD") })
    }

    @Test
    fun aLookupThatToleratesAbsenceDoesNotListTheParent() {
        server.mlstReply = listOf(INVALID_PATHNAME)

        assertNull(Client.listFileOrNull(server.path("/d/new.txt") as Client.Path, true))
        assertFalse(
            server.commands.toString(),
            server.commands.any { it.startsWith("MLSD") || it.startsWith("LIST") }
        )
    }

    private fun assertFailsButNotAsMissing(path: Path) {
        val failure = assertThrows(IOException::class.java) { lookUp(path) }

        assertFalse(failure.toString(), failure is NoSuchFileException)
    }

    @Test
    fun anUnreadableMlstAnswerDoesNotSayThatTheFileIsMissing() {
        server.mlstReply = listOf("250-Listing", " garbage", "250 End")

        val failure = assertThrows(IOException::class.java) { lookUp(server.path("/d/a.txt")) }

        assertFalse(failure.toString(), failure is NoSuchFileException)
    }

    private companion object {
        const val INVALID_PATHNAME = "501 Not a valid pathname."
    }
}
