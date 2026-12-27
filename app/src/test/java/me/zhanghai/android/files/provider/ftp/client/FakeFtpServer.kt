/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.Path
import java8.nio.file.Paths
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A local FTP server for tests that keeps its [files] in memory and records every command line it
 * receives. A transfer can be cut short or answered with a negative reply.
 */
class FakeFtpServer : AutoCloseable {
    private val server = listen()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val connections = AtomicInteger()

    val files: MutableMap<String, ByteArray> = ConcurrentHashMap()

    /** The command lines as received, over all connections. */
    val commands = CopyOnWriteArrayList<String>()

    /** The most bytes a download sends before the data connection is closed. */
    @Volatile
    var downloadLimit = Int.MAX_VALUE

    /** The reply after the data connection of a download was closed. */
    @Volatile
    var downloadReply = TRANSFER_COMPLETE

    /** The reply after an upload was received. A negative one leaves [files] unchanged. */
    @Volatile
    var uploadReply = TRANSFER_COMPLETE

    /** How many control connections were opened so far. */
    val connectionCount: Int
        get() = connections.get()

    init {
        thread(isDaemon = true) {
            ignoringClosedSockets {
                while (true) {
                    val socket = server.accept()
                    sockets += socket
                    connections.incrementAndGet()
                    thread(isDaemon = true) {
                        ignoringClosedSockets { socket.use { Session(it).serve() } }
                    }
                }
            }
        }
    }

    fun path(path: String): Path = Paths.get(URI("ftp://user@127.0.0.1:${server.localPort}$path"))

    override fun close() {
        server.close()
        sockets.forEach { it.close() }
    }

    private inner class Session(private val control: Socket) {
        private var passive: ServerSocket? = null
        private var restartOffset = 0

        fun serve() {
            val reader = control.getInputStream().bufferedReader()
            reply("220 Ready")
            while (true) {
                val line = reader.readLine() ?: return
                commands += line
                val argument = line.substringAfter(' ', "")
                when (line.substringBefore(' ').uppercase()) {
                    "USER" -> reply("331 Password required")
                    "PASS" -> reply("230 Logged in")
                    "FEAT" -> reply(
                        "211-Features", " MLST type*;size*;modify*;", " REST STREAM", " MFMT",
                        "211 End"
                    )
                    "TYPE", "NOOP" -> reply("200 OK")
                    "MFMT" -> reply("213 OK")
                    "QUIT" -> {
                        reply("221 Bye")
                        return
                    }
                    else -> serveFileCommand(line.substringBefore(' ').uppercase(), argument)
                }
            }
        }

        private fun serveFileCommand(command: String, argument: String) {
            when (command) {
                "PASV" -> enterPassiveMode()
                "REST" -> {
                    restartOffset = argument.toInt()
                    reply("350 Restarting")
                }
                "MLST" -> describe(argument)
                "RETR" -> sendFile(argument)
                "STOR" -> receiveFile(argument)
                "DELE" ->
                    reply(if (files.remove(argument) != null) "250 Deleted" else NO_SUCH_FILE)
                else -> reply("502 Not implemented")
            }
        }

        private fun reply(vararg lines: String) {
            control.getOutputStream().apply {
                write(lines.joinToString("") { "$it\r\n" }.toByteArray())
                flush()
            }
        }

        private fun enterPassiveMode() {
            passive?.close()
            val port = listen().also { passive = it }.localPort
            reply("227 Entering Passive Mode (127,0,0,1,${port / 256},${port % 256})")
        }

        private fun describe(path: String) {
            val file = files[path] ?: return reply(NO_SUCH_FILE)
            reply(
                "250-Listing", " type=file;size=${file.size};modify=20260101000000; $path",
                "250 End"
            )
        }

        private fun sendFile(path: String) {
            val offset = restartOffset.also { restartOffset = 0 }
            val file = files[path] ?: return reply(NO_SUCH_FILE)
            reply("150 Opening data connection")
            // The client may close the data connection before it has read everything.
            ignoringClosedSockets {
                transfer {
                    val start = offset.coerceAtMost(file.size)
                    val length = (file.size - start).coerceAtMost(downloadLimit)
                    it.getOutputStream().write(file, start, length)
                }
            }
            reply(downloadReply)
        }

        private fun receiveFile(path: String) {
            reply("150 Opening data connection")
            val bytes = transfer { it.getInputStream().readBytes() }
            if (uploadReply == TRANSFER_COMPLETE) {
                files[path] = bytes
            }
            reply(uploadReply)
        }

        private fun <R> transfer(block: (Socket) -> R): R =
            passive!!.use { it.accept().use(block) }.also { passive = null }
    }

    companion object {
        const val TRANSFER_COMPLETE = "226 Transfer complete"
        const val TRANSFER_ABORTED = "426 Transfer aborted"
        private const val NO_SUCH_FILE = "550 No such file"

        private fun listen() = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))

        private inline fun ignoringClosedSockets(block: () -> Unit) {
            try {
                block()
            } catch (ignored: IOException) {
                // The other side or the test closed the socket.
            }
        }
    }
}
