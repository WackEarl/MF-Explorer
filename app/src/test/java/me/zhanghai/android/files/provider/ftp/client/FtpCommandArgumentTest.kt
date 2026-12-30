/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.time.Instant
import java8.nio.file.Path as Java8Path

/** An argument that a command cannot carry is rejected before anything is sent for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpCommandArgumentTest {
    private val servers = mutableListOf<FakeFtpServer>()

    private var password = "pw"

    private val content = ByteArray(50) { it.toByte() }

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = password
        }
    }

    @After
    fun tearDown() {
        servers.forEach { it.close() }
        Client.dropIdleClients()
    }

    private fun start(server: FakeFtpServer = FakeFtpServer()): FakeFtpServer {
        servers += server
        server.files[FILE] = content
        return server
    }

    /** A path with any remote path, also one that the path of the provider doesn't allow. */
    private class RawPath(
        private val path: Java8Path,
        override val remotePath: String,
        override val authority: Authority = (path as Client.Path).authority
    ) : Java8Path by path, Client.Path {
        override fun resolve(other: String): RawPath =
            RawPath(path, "$remotePath/$other", authority)

        override fun resolveSibling(other: String): RawPath =
            RawPath(path, "${remotePath.substringBeforeLast('/')}/$other", authority)
    }

    private fun FakeFtpServer.raw(remotePath: String) = RawPath(path(FILE), remotePath)

    /** The commands after the first [count] ones, without the check of a pooled client. */
    private fun FakeFtpServer.commandsAfter(count: Int): List<String> =
        commands.drop(count).filter { it != "NOOP" }

    private fun download(path: Client.Path): ByteArray =
        Client.retrieveFile(path).use { it.readBytes() }

    private fun write(path: Client.Path, isAppend: Boolean, position: Long = 0) {
        Client.openByteChannel(path, isAppend).use {
            if (!isAppend) {
                it.position(position)
            }
            it.write(ByteBuffer.wrap(byteArrayOf(1)))
        }
    }

    /**
     * Runs the [operation] for every unsupported argument.
     *
     * @param sent the commands that may still be sent, for other arguments
     */
    private fun assertRejected(
        vararg sent: String,
        operation: (FakeFtpServer, Client.Path) -> Unit
    ) {
        val server = start()
        // Connects and asks for the features.
        Client.setLastModifiedTime(server.raw(FILE), Instant.EPOCH)
        for (separator in SEPARATORS) {
            val commandCount = server.commands.size

            val exception = assertThrows(InvalidCommandArgumentException::class.java) {
                operation(server, server.raw("/first${separator}second"))
            }

            assertFalse("first" in exception.message!! || "second" in exception.message!!)
            // The reply to this download shows that the server has read everything before it.
            assertArrayEquals(content, download(server.raw(FILE)))
            assertEquals(
                listOf(*sent, "PASV", "RETR $FILE"), server.commandsAfter(commandCount)
            )
        }
        assertEquals(1, server.connectionCount)
        assertEquals(setOf(FILE), server.files.keys)
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenCreatingADirectory() {
        assertRejected { _, path -> Client.createDirectory(path) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenDeletingAFile() {
        assertRejected { _, path -> Client.deleteFile(path) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenDeletingADirectory() {
        assertRejected { _, path -> Client.deleteDirectory(path) }
    }

    @Test
    fun unsupportedArgumentIsRejectedAsRenameSource() {
        assertRejected { server, path -> Client.renameFile(path, server.raw("/new")) }
    }

    @Test
    fun unsupportedArgumentIsRejectedAsRenameTarget() {
        assertRejected("RNFR $FILE") { server, path -> Client.renameFile(server.raw(FILE), path) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenUploading() {
        assertRejected { _, path -> Client.storeFile(path).close() }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenDownloading() {
        assertRejected { _, path -> download(path) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenAppending() {
        assertRejected { _, path -> write(path, isAppend = true) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenReadingAChannel() {
        assertRejected { _, path ->
            Client.openByteChannel(path, false).use {
                it.position(7)
                it.read(ByteBuffer.allocate(1))
            }
        }
    }

    // The next transfer of the same client must not start at the position of the rejected one.
    @Test
    fun unsupportedArgumentIsRejectedWhenWritingAChannel() {
        assertRejected { _, path -> write(path, isAppend = false, position = 7) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenListing() {
        assertRejected { _, path -> Client.listDirectory(path) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenReadingAttributes() {
        assertRejected { _, path -> Client.listFile(path, true) }
    }

    @Test
    fun unsupportedArgumentIsRejectedWhenSettingTheModifiedTime() {
        assertRejected { _, path -> Client.setLastModifiedTime(path, Instant.EPOCH) }
    }

    @Test
    fun unsupportedArgumentIsRejectedAtLogin() {
        val server = start()
        for (separator in SEPARATORS) {
            password = "first${separator}second"
            assertThrows(InvalidCommandArgumentException::class.java) {
                download(server.raw(FILE))
            }
            password = "pw"
            val authority = server.raw(FILE).authority.copy(username = "first${separator}second")
            assertThrows(InvalidCommandArgumentException::class.java) {
                download(RawPath(server.path(FILE), FILE, authority))
            }
        }

        assertArrayEquals(content, download(server.raw(FILE)))
        assertTrue("${server.commands}", server.commands.none { "first" in it || "second" in it })
    }

    @Test
    fun everyProtocolRejectsAnUnsupportedArgument() {
        for (protocol in Protocol.entries) {
            for (separator in SEPARATORS) {
                assertThrows("$protocol", InvalidCommandArgumentException::class.java) {
                    protocol.createClient().sendCommand("NOOP", "first${separator}second")
                }
            }
        }
    }

    @Test
    fun otherArgumentsAreSentUnchanged() {
        assertOtherArgumentsAreSent(start())
    }

    @Test
    fun otherArgumentsAreSentUnchangedOverTls() {
        val server = start(FakeFtpServer("ftps", createTestTlsServerSocketFactory()))
        assertOtherArgumentsAreSent(server)
        assertTrue("PROT P" in server.commands)

        val commandCount = server.commands.size
        for (separator in SEPARATORS) {
            assertThrows(InvalidCommandArgumentException::class.java) {
                download(server.raw("/first${separator}second"))
            }
        }
        assertArrayEquals(content, download(server.raw(FILE)))
        assertEquals(listOf("PASV", "RETR $FILE"), server.commandsAfter(commandCount))
    }

    private fun assertOtherArgumentsAreSent(server: FakeFtpServer) {
        password = "pässword with spaces"
        val directory = "/Café menü"
        val file = "$directory/Résumé 1.txt"
        val renamed = "$directory/Ångström\t2.txt"

        Client.createDirectory(server.raw(directory))
        Client.storeFile(server.raw(file)).use { it.write(content) }
        write(server.raw(file), isAppend = true)
        Client.renameFile(server.raw(file), server.raw(renamed))
        Client.setLastModifiedTime(server.raw(renamed), Instant.EPOCH)

        assertArrayEquals(content + 1, download(server.raw(renamed)))
        assertEquals(51, Client.listFile(server.raw(renamed), true).size)
        assertEquals(
            listOf(renamed),
            Client.listDirectory(server.path("/").resolve(directory) as Client.Path)
                .map { it.remotePath }
        )
        Client.deleteFile(server.raw(renamed))
        Client.deleteDirectory(server.raw(directory))

        assertEquals(setOf(FILE), server.files.keys)
        assertEquals(1, server.connectionCount)
        val expected = listOf(
            "PASS $password", "MKD $directory", "STOR $file", "APPE $file", "RNFR $file",
            "RNTO $renamed", "MFMT 19700101000000 $renamed", "RETR $renamed", "MLST $renamed",
            "MLSD $directory", "DELE $renamed", "RMD $directory"
        )
        assertEquals(expected, server.commands.filter { it in expected })
    }

    private companion object {
        const val FILE = "/file.bin"
        val SEPARATORS = listOf("\r", "\n", "\r\n", "\u0000")
    }
}
