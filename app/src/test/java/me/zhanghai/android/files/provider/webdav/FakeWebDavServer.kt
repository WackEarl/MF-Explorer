/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlin.concurrent.thread

/**
 * A local WebDAV server for tests that knows the folder /src and keeps its [files] in memory, and
 * records every request. With [hasPartialPut] it answers like Apache: a PUT with Content-Range
 * writes into the file, and a PUT without it replaces the file, whatever a Range header says.
 */
internal class FakeWebDavServer : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val connections = CopyOnWriteArrayList<Socket>()
    private val threads = CopyOnWriteArrayList<Thread>()

    /** The method and path of every request, in the order received. */
    val requests = CopyOnWriteArrayList<String>()

    /** Answers a request without an Authorization header with 401. */
    @Volatile
    var requiresAuthentication = false

    /** Redirects a request for a path to the location it maps to. */
    @Volatile
    var redirects: Map<String, String> = emptyMap()

    /** The Authorization header of every request, in the order of [requests]. */
    val authorizations = CopyOnWriteArrayList<String?>()

    @Volatile
    var move = Move.PERFORM

    enum class Move { PERFORM, REFUSE, DROP }

    val files: MutableMap<String, ByteArray> =
        ConcurrentHashMap(mapOf("/a.txt" to "content".toByteArray()))

    /** Whether the server is Apache with partial PUT. */
    @Volatile
    var hasPartialPut = true

    /** Answers a PUT with this status instead of storing it, if not null. */
    @Volatile
    var refusePut: (ByteArray) -> String? = { null }

    /**
     * Takes over a request after its headers, before the body is read, if it returns true. The
     * connection is closed when it returns.
     */
    @Volatile
    var takeOver: (method: String, input: InputStream, connection: Socket) -> Boolean =
        { _, _, _ -> false }

    /** Runs after a request was read, before it is answered. */
    @Volatile
    var beforeReply: (method: String) -> Unit = {}

    private val closed = CountDownLatch(1)

    /** Keeps a connection open without doing anything until the server is closed. */
    fun stall() {
        closed.await()
    }

    fun answer(connection: Socket, status: String) {
        connection.reply(status)
    }

    /** The headers and body of every PUT, in the order received. */
    val puts = CopyOnWriteArrayList<Put>()

    class Put(val contentRange: String?, val range: String?, val body: String)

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

    val port: Int
        get() = socket.localPort

    fun path(path: String): Path =
        Paths.get(URI("dav://user@127.0.0.1:$port$path"))

    override fun close() {
        closed.countDown()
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
        if (takeOver(method, input, connection)) {
            requests += "$method $path"
            return
        }
        val body = input.readBody(headers)
        requests += "$method $path"
        authorizations += headers["authorization"]
        beforeReply(method)
        val redirect = redirects[path]
        when {
            requiresAuthentication && headers["authorization"] == null -> connection.reply(
                "401 Unauthorized", headers = listOf("WWW-Authenticate: Basic realm=\"x\"")
            )
            redirect != null -> connection.reply(
                "301 Moved Permanently", headers = listOf("Location: $redirect")
            )
            else -> perform(connection, method, path, headers, body)
        }
    }

    private fun perform(
        connection: Socket,
        method: String,
        path: String,
        headers: Map<String, String>,
        body: ByteArray
    ) {
        when (method) {
            "PROPFIND" -> describe(connection, path)
            "MOVE" -> replyToMove(connection)
            "OPTIONS" -> describeServer(connection)
            "GET" -> connection.reply("200 OK", files[path]?.decodeToString().orEmpty())
            "PUT" -> store(connection, path, headers, body)
            "MKCOL" -> connection.reply("201 Created")
            "DELETE" -> connection.reply("204 No Content")
            else -> connection.reply("501 Not Implemented")
        }
    }

    private fun replyToMove(connection: Socket) {
        when (move) {
            Move.PERFORM -> connection.reply("201 Created")
            Move.REFUSE -> connection.reply("403 Forbidden")
            Move.DROP -> {}
        }
    }

    private fun describeServer(connection: Socket) {
        val headers = if (hasPartialPut) {
            listOf(
                "Server: Apache/2.4.68 (Debian)", "DAV: 1,2",
                "DAV: <http://apache.org/dav/propset/fs/1>"
            )
        } else {
            listOf("Server: nginx", "DAV: 1,2")
        }
        connection.reply("200 OK", headers = headers)
    }

    private fun store(
        connection: Socket,
        path: String,
        headers: Map<String, String>,
        body: ByteArray
    ) {
        val contentRange = headers["content-range"]
        puts += Put(contentRange, headers["range"], body.decodeToString())
        refusePut(body)?.let { return connection.reply(it) }
        files[path] = if (hasPartialPut && contentRange != null) {
            val offset = contentRange.removePrefix("bytes ").substringBefore('-').toInt()
            val old = files[path] ?: byteArrayOf()
            val new = old.copyOf(maxOf(old.size, offset + body.size))
            body.copyInto(new, offset)
            new
        } else {
            body
        }
        connection.reply("201 Created")
    }

    private fun describe(connection: Socket, path: String) {
        val properties = if (path.trimEnd('/') == "/src") {
            "<d:resourcetype><d:collection/></d:resourcetype>"
        } else {
            val file = files[path] ?: return connection.reply("404 Not Found")
            "<d:resourcetype></d:resourcetype>" +
                "<d:getcontentlength>${file.size}</d:getcontentlength>"
        }
        connection.reply(
            "207 Multi-Status",
            "<?xml version=\"1.0\" encoding=\"utf-8\"?><d:multistatus xmlns:d=\"DAV:\">" +
                "<d:response><d:href>$path</d:href><d:propstat><d:prop>" +
                properties + "</d:prop>" +
                "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>" +
                "</d:multistatus>"
        )
    }

    private fun Socket.reply(
        status: String,
        body: String = "",
        headers: List<String> = emptyList()
    ) {
        val bytes = body.toByteArray()
        val head = "HTTP/1.1 $status\r\nConnection: close\r\n" +
            headers.joinToString("") { "$it\r\n" } +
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

    private fun InputStream.readBody(headers: Map<String, String>): ByteArray {
        if (headers["transfer-encoding"] != "chunked") {
            return readExactly(headers["content-length"]?.toInt() ?: 0)
        }
        val body = ByteArrayOutputStream()
        while (true) {
            val size = readHeaderLine().substringBefore(';').trim().toInt(16)
            if (size == 0) {
                break
            }
            body.write(readExactly(size))
            readHeaderLine()
        }
        while (readHeaderLine().isNotEmpty()) {
            // Trailers.
        }
        return body.toByteArray()
    }

    private fun InputStream.readExactly(count: Int): ByteArray {
        val bytes = ByteArray(count)
        var length = 0
        while (length < count) {
            val read = read(bytes, length, count - length)
            if (read == -1) {
                throw IOException("Truncated request")
            }
            length += read
        }
        return bytes
    }

    private companion object {
        const val JOIN_MILLIS = 5000L
    }
}
