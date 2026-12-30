/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import net.schmizz.sshj.common.LoggerFactory
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.direct.SessionFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import kotlin.concurrent.thread

class SftpSymlinkTest {
    @Test
    fun openSshGetsTheTargetFirst() {
        assertEquals("target" to "link", sentPaths("SSH-2.0-OpenSSH_9.6"))
    }

    @Test
    fun dropbearGetsTheTargetFirst() {
        assertEquals("target" to "link", sentPaths("SSH-2.0-dropbear_2022.83"))
    }

    @Test
    fun theCaseOfTheServerVersionDoesNotMatter() {
        assertEquals("target" to "link", sentPaths("openssh_for_Windows_9.5"))
    }

    @Test
    fun anotherServerGetsTheLinkFirst() {
        assertEquals("link" to "target", sentPaths("SSH-2.0-mod_sftp"))
    }

    @Test
    fun anEmptyServerVersionGetsTheLinkFirst() {
        assertEquals("link" to "target", sentPaths(""))
    }

    /** The two paths that a server of the given version receives for a symbolic link. */
    private fun sentPaths(serverVersion: String): Pair<String, String> {
        val fromClient = PipedInputStream()
        val clientOutput = PipedOutputStream(fromClient)
        val toClient = PipedOutputStream()
        val clientInput = PipedInputStream(toClient)
        var paths = "" to ""
        val server = thread {
            val input = DataInputStream(fromClient)
            val output = DataOutputStream(toClient)
            // SSH_FXP_INIT, answered with SSH_FXP_VERSION 3.
            input.readPacket()
            output.writePacket(2) { writeInt(3) }
            // SSH_FXP_SYMLINK, answered with SSH_FXP_STATUS OK.
            val request = input.readPacket()
            request.readByte()
            val id = request.readInt()
            paths = request.readString() to request.readString()
            output.writePacket(101) {
                writeInt(id)
                writeInt(0)
                writeInt(0)
                writeInt(0)
            }
        }
        val subsystem = fake<Session.Subsystem> {
            when (it) {
                "getInputStream" -> clientInput
                "getOutputStream" -> clientOutput
                "getRemoteMaxPacketSize" -> 32768
                "getRemoteSocketAddress" -> InetSocketAddress.createUnresolved("server", 22)
                "getRemoteCharset" -> Charsets.UTF_8
                "isOpen" -> true
                else -> null
            }
        }
        val session = fake<Session> {
            when (it) {
                "startSubsystem" -> subsystem
                "getLoggerFactory" -> LoggerFactory.DEFAULT
                else -> null
            }
        }
        val sessionFactory = fake<SessionFactory> {
            when (it) {
                "startSession" -> session
                "getRemoteSocketAddress" -> InetSocketAddress.createUnresolved("server", 22)
                else -> null
            }
        }

        newSftpClient(sessionFactory, serverVersion).symlink("link", "target")

        server.join()
        return paths
    }

    private inline fun <reified T> fake(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            answer(method.name)
        } as T

    private fun DataInputStream.readPacket(): DataInputStream =
        DataInputStream(ByteArray(readInt()).also { readFully(it) }.inputStream())

    private fun DataInputStream.readString(): String =
        String(ByteArray(readInt()).also { readFully(it) })

    private fun DataOutputStream.writePacket(type: Int, payload: DataOutputStream.() -> Unit) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeByte(type)
            payload()
        }
        writeInt(bytes.size())
        write(bytes.toByteArray())
        flush()
    }
}
