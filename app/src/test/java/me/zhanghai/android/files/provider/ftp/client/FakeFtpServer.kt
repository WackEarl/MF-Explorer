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
import javax.net.ServerSocketFactory
import kotlin.concurrent.thread

/**
 * A local FTP server for tests that keeps its [files] in memory and records every command line it
 * receives. A transfer can be cut short or answered with a negative reply. With the scheme ftps and
 * a TLS socket factory, both the control and the data connections use TLS from the start.
 */
class FakeFtpServer(
    private val scheme: String = "ftp",
    private val serverSockets: ServerSocketFactory = ServerSocketFactory.getDefault()
) : AutoCloseable {
    private val server = listen()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val connections = AtomicInteger()
    private val openSessions = AtomicInteger()

    val files: MutableMap<String, ByteArray> = ConcurrentHashMap()

    /** The paths of the directories that MLST knows. */
    val directories: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Symbolic links to their targets, only listed by LIST, so use them without MLST. */
    val symbolicLinks: MutableMap<String, String> = ConcurrentHashMap()

    /** The reply to MKD. A negative one creates nothing. */
    @Volatile
    var mkdReply = "257 Created"

    /** Whether a rename onto an existing file is refused. Without it the file is replaced. */
    @Volatile
    var refuseRenameOntoExisting = false

    /** Decides what happens to a rename, given the old and the new path. */
    @Volatile
    var onRename: (String, String) -> Rename = { _, _ -> Rename.PERFORM }

    enum class Rename {
        PERFORM,
        REFUSE,
        /** The rename is carried out, but the connection is closed instead of replying. */
        PERFORM_AND_DROP_REPLY
    }

    /** A reply starting with this is preceded once by a line that is no reply. */
    @Volatile
    var unreadableLineBefore: String? = null

    /** Whether the server offers REST STREAM. */
    @Volatile
    var hasRest = true

    /** Whether the server offers MFMT. */
    @Volatile
    var hasMfmt = true

    /** How many entries LIST and MLSD send before [listCompletionReply]. */
    @Volatile
    var listLimit = Int.MAX_VALUE

    /** The reply after a listing was sent. */
    @Volatile
    var listCompletionReply = TRANSFER_COMPLETE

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

    /** Whether the server offers MLST; without it a file is looked up in its parent's LIST. */
    @Volatile
    var hasMlst = true

    /** Answers MLST instead of the description of the file, if set. */
    @Volatile
    var mlstReply: List<String>? = null

    /** Answers LIST and MLSD instead of the listing, if set. */
    @Volatile
    var listReply: String? = null

    /** Called when a file is about to be deleted. */
    @Volatile
    var onDelete: (() -> Unit)? = null

    /** Whether the connection is closed instead of replying to a delete that was carried out. */
    @Volatile
    var dropDeleteReply = false

    /** How many control connections were opened so far. */
    val connectionCount: Int
        get() = connections.get()

    /** How many control connections the client has not closed. */
    val openConnectionCount: Int
        get() = openSessions.get()

    init {
        thread(isDaemon = true) {
            ignoringClosedSockets {
                while (true) {
                    val socket = server.accept()
                    sockets += socket
                    connections.incrementAndGet()
                    openSessions.incrementAndGet()
                    thread(isDaemon = true) {
                        ignoringClosedSockets { socket.use { Session(it).serve() } }
                        openSessions.decrementAndGet()
                    }
                }
            }
        }
    }

    fun path(path: String): Path = Paths.get(URI("$scheme://user@127.0.0.1:${server.localPort}$path"))

    override fun close() {
        server.close()
        sockets.forEach { it.close() }
    }

    private fun listen(): ServerSocket =
        serverSockets.createServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))

    private inner class Session(private val control: Socket) {
        private var passive: ServerSocket? = null
        private var restartOffset = 0
        private var renameSource = ""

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
                        *listOfNotNull(
                            "211-Features", " MLST type*;size*;modify*;".takeIf { hasMlst },
                            " REST STREAM".takeIf { hasRest }, " MFMT".takeIf { hasMfmt },
                            "211 End"
                        ).toTypedArray()
                    )
                    "SYST" -> reply("215 UNIX Type: L8")
                    "TYPE", "NOOP", "PBSZ", "PROT" -> reply("200 OK")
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
                "MLST" -> describe(argument)
                "SIZE" -> reply(files[argument]?.let { "213 ${it.size}" } ?: NO_SUCH_FILE)
                "MKD" -> makeDirectory(argument)
                "RMD" -> {
                    directories -= argument
                    reply("250 Removed")
                }
                "RNFR" -> {
                    renameSource = argument
                    val exists = argument in files || argument in directories
                    reply(if (exists) "350 Ready for the new name" else NO_SUCH_FILE)
                }
                "RNTO" -> renameTo(argument)
                "DELE" -> delete(argument)
                else -> serveTransferCommand(command, argument)
            }
        }

        private fun serveTransferCommand(command: String, argument: String) {
            when (command) {
                "PASV" -> enterPassiveMode()
                "REST" -> {
                    restartOffset = argument.toInt()
                    reply("350 Restarting")
                }
                "MLSD" -> listDirectory(argument)
                "LIST" -> listUnix(argument.removePrefix("-a "))
                "RETR" -> sendFile(argument)
                "STOR" -> {
                    // After REST, the upload keeps what is before the offset.
                    val offset = restartOffset.also { restartOffset = 0 }
                    receiveFile(argument, files[argument]?.copyOf(offset) ?: byteArrayOf())
                }
                "APPE" -> receiveFile(argument, files[argument] ?: byteArrayOf())
                else -> reply("502 Not implemented")
            }
        }

        private fun reply(vararg lines: String) {
            val isGarbled = unreadableLineBefore?.let { lines.first().startsWith(it) } == true
            if (isGarbled) {
                unreadableLineBefore = null
            }
            val sent = if (isGarbled) listOf("?") + lines else lines.toList()
            control.getOutputStream().apply {
                write(sent.joinToString("") { "$it\r\n" }.toByteArray())
                flush()
            }
        }

        private fun enterPassiveMode() {
            passive?.close()
            val port = listen().also { passive = it }.localPort
            reply("227 Entering Passive Mode (127,0,0,1,${port / 256},${port % 256})")
        }

        private fun makeDirectory(path: String) {
            if (mkdReply.startsWith("2")) {
                directories += path
            }
            reply(mkdReply)
        }

        private fun describe(path: String) {
            mlstReply?.let { return reply(*it.toTypedArray()) }
            val facts = if (path in directories) {
                "type=dir"
            } else {
                files[path]?.let { "type=file;size=${it.size}" } ?: return reply(NO_SUCH_FILE)
            }
            reply("250-Listing", " $facts;modify=20260101000000; $path", "250 End")
        }

        private fun listDirectory(path: String) {
            listReply?.let { return reply(it) }
            val prefix = "${path.trimEnd('/')}/"
            val lines = files.filterKeys { it.substringBeforeLast('/') + "/" == prefix }
                .map { (file, content) ->
                    val name = file.removePrefix(prefix)
                    "type=file;size=${content.size};modify=20260101000000; $name\r\n"
                }
            reply("150 Opening data connection")
            val sent = lines.take(listLimit).joinToString("").toByteArray()
            transfer { it.getOutputStream().write(sent) }
            reply(listCompletionReply)
        }

        private fun listUnix(path: String) {
            listReply?.let { return reply(it) }
            val prefix = "${resolveDots(path).trimEnd('/')}/"
            val lines = files.filterKeys { it.substringBeforeLast('/') + "/" == prefix }
                .map { (file, content) ->
                    val name = file.removePrefix(prefix)
                    "-rw-r--r-- 1 user group ${content.size} Jan 01 2026 $name\r\n"
                } + symbolicLinks.filterKeys { it.substringBeforeLast('/') + "/" == prefix }
                .map { (link, linkTarget) ->
                    val name = link.removePrefix(prefix)
                    "lrwxrwxrwx 1 user group 1 Jan 01 2026 $name -> $linkTarget\r\n"
                }
            reply("150 Opening data connection")
            val sent = lines.take(listLimit).joinToString("").toByteArray()
            transfer { it.getOutputStream().write(sent) }
            reply(listCompletionReply)
        }

        /** Resolves the ".." segments of a path, as a server does. */
        private fun resolveDots(path: String): String {
            val segments = mutableListOf<String>()
            path.split('/').forEach {
                if (it == "..") segments.removeLastOrNull() else segments += it
            }
            return segments.joinToString("/")
        }

        private fun delete(path: String) {
            onDelete?.invoke()
            val isDeleted = files.remove(path) != null
            if (isDeleted && dropDeleteReply) {
                control.close()
            } else {
                reply(if (isDeleted) "250 Deleted" else NO_SUCH_FILE)
            }
        }

        private fun renameTo(target: String) {
            val action = onRename(renameSource, target)
            if (action == Rename.REFUSE || (refuseRenameOntoExisting && target in files)) {
                return reply("553 Rename refused")
            }
            val file = files.remove(renameSource) ?: return reply(NO_SUCH_FILE)
            files[target] = file
            if (action == Rename.PERFORM_AND_DROP_REPLY) {
                control.close()
            } else {
                reply("250 Renamed")
            }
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

        private fun receiveFile(path: String, start: ByteArray = byteArrayOf()) {
            reply("150 Opening data connection")
            val bytes = start + transfer { it.getInputStream().readBytes() }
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

        private inline fun ignoringClosedSockets(block: () -> Unit) {
            try {
                block()
            } catch (ignored: IOException) {
                // The other side or the test closed the socket.
            }
        }
    }
}
