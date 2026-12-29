/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlin.concurrent.thread
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.webdav.client.Authentication
import me.zhanghai.android.files.provider.webdav.client.Authenticator
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.Client
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A folder whose rename fails must not be replaced by an empty copy and then deleted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebDavFolderMoveTest {
    private val server = FakeWebDavServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority): Authentication =
                NoneAuthentication
        }
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun aRefusedFolderMoveFails() {
        server.move = Move.REFUSE

        assertThrows(IOException::class.java) { moveFolder() }

        assertNothingCopiedOrDeleted()
    }

    @Test
    fun aFolderMoveWithALostConnectionFails() {
        server.move = Move.DROP

        assertThrows(IOException::class.java) { moveFolder() }

        assertNothingCopiedOrDeleted()
    }

    @Test
    fun aFolderIsMovedByRenamingIt() {
        moveFolder()

        assertTrue(server.requests.toString(), "MOVE /src/" in server.requests)
        assertNothingCopiedOrDeleted()
    }

    @Test
    fun aRefusedFileMoveStillFallsBackToCopying() {
        server.move = Move.REFUSE

        server.path("/a.txt").moveTo(server.path("/b.txt"))

        val changes = server.requests.filterNot { it.startsWith("PROPFIND ") }
        assertEquals(
            listOf("MOVE /a.txt", "GET /a.txt", "PUT /b.txt", "DELETE /a.txt"), changes
        )
    }

    private fun moveFolder() {
        server.path("/src").moveTo(server.path("/dst"))
    }

    private fun assertNothingCopiedOrDeleted() {
        val requests = server.requests
        assertTrue(
            requests.toString(),
            requests.none { it.startsWith("MKCOL ") || it.startsWith("DELETE ") }
        )
    }

    private enum class Move { PERFORM, REFUSE, DROP }

    /** Knows the folder /src and the file /a.txt, and records every request. */
    private class FakeWebDavServer : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val connections = CopyOnWriteArrayList<Socket>()
        private val threads = CopyOnWriteArrayList<Thread>()

        /** The method and path of every request, in the order received. */
        val requests = CopyOnWriteArrayList<String>()

        @Volatile
        var move = Move.PERFORM

        private val acceptor = thread(isDaemon = true) {
            try {
                while (true) {
                    val connection = socket.accept()
                    connections += connection
                    threads += thread(isDaemon = true) { serve(connection) }
                }
            } catch (ignored: IOException) {
                // The test closed the socket.
            }
        }

        fun path(path: String): Path =
            Paths.get(URI("dav://user@127.0.0.1:${socket.localPort}$path"))

        override fun close() {
            socket.close()
            connections.forEach { it.close() }
            acceptor.join(JOIN_MILLIS)
            threads.forEach { it.join(JOIN_MILLIS) }
        }

        private fun serve(connection: Socket) {
            try {
                connection.use { answer(it) }
            } catch (ignored: IOException) {
                // The client or the test closed the connection.
            }
        }

        private fun answer(connection: Socket) {
            val input = connection.getInputStream().buffered()
            val requestLine = input.readHeaderLine()
            if (requestLine.isEmpty()) {
                return
            }
            val (method, path) = requestLine.split(' ')
            val headers = generateSequence { input.readHeaderLine().takeIf { it.isNotEmpty() } }
                .associate {
                    it.substringBefore(':').lowercase() to it.substringAfter(':').trim()
                }
            if (headers["expect"] != null) {
                connection.getOutputStream().write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            }
            input.skipBody(headers)
            requests += "$method $path"
            when (method) {
                "PROPFIND" -> describe(connection, path)
                "MOVE" -> when (move) {
                    Move.PERFORM -> connection.reply("201 Created")
                    Move.REFUSE -> connection.reply("403 Forbidden")
                    Move.DROP -> {}
                }
                "GET" -> connection.reply("200 OK", "content")
                "PUT", "MKCOL" -> connection.reply("201 Created")
                "DELETE" -> connection.reply("204 No Content")
                else -> connection.reply("501 Not Implemented")
            }
        }

        private fun describe(connection: Socket, path: String) {
            val type = when (path.trimEnd('/')) {
                "/src" -> "<d:collection/>"
                "/a.txt" -> ""
                else -> return connection.reply("404 Not Found")
            }
            connection.reply(
                "207 Multi-Status",
                "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:multistatus xmlns:d=\"DAV:\">" +
                    "<d:response><d:href>$path</d:href><d:propstat><d:prop>" +
                    "<d:resourcetype>$type</d:resourcetype></d:prop>" +
                    "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>" +
                    "</d:multistatus>"
            )
        }

        private fun Socket.reply(status: String, body: String = "") {
            val bytes = body.toByteArray()
            val head = "HTTP/1.1 $status\r\nConnection: close\r\n" +
                "Content-Type: application/xml; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n\r\n"
            getOutputStream().apply {
                write(head.toByteArray() + bytes)
                flush()
            }
        }

        private fun InputStream.readHeaderLine(): String {
            val line = StringBuilder()
            while (true) {
                val byte = read()
                if (byte == -1 || byte == '\n'.code) {
                    return line.toString().trimEnd('\r')
                }
                line.append(byte.toChar())
            }
        }

        private fun InputStream.skipBody(headers: Map<String, String>) {
            if (headers["transfer-encoding"] == "chunked") {
                while (true) {
                    val size = readHeaderLine().substringBefore(';').trim().toInt(16)
                    if (size == 0) {
                        break
                    }
                    readExactly(size)
                    readHeaderLine()
                }
                while (readHeaderLine().isNotEmpty()) {
                    // Trailers.
                }
            } else {
                readExactly(headers["content-length"]?.toInt() ?: 0)
            }
        }

        private fun InputStream.readExactly(count: Int) {
            repeat(count) {
                if (read() == -1) {
                    throw IOException("Truncated request")
                }
            }
        }

        private companion object {
            const val JOIN_MILLIS = 5000L
        }
    }
}
