/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java8.nio.file.AccessDeniedException
import java8.nio.file.StandardOpenOption
import kotlin.concurrent.thread
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.webdav.client.Authentication
import me.zhanghai.android.files.provider.webdav.client.Authenticator
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.Client
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An upload always ends, with success, with an error, or by being interrupted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebDavUploadTest {
    private val server = FakeWebDavServer()

    private val content = ByteArray(32 * 1024 * 1024)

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

    @Test(timeout = TIMEOUT)
    fun aRefusalWhileTheServerStopsReadingFailsTheUpload() {
        onPut { _, connection ->
            server.answer(connection, FULL)
            server.stall()
        }

        // The status is lost because the write timeout closes the connection.
        assertThrows(IOException::class.java) { upload(content) }
    }

    @Test(timeout = TIMEOUT)
    fun anEarlyRefusalFailsTheUploadWithItsStatus() {
        onPut { input, connection ->
            server.answer(connection, FULL)
            val buffer = ByteArray(8192)
            while (input.read(buffer) != -1) {
                // Reads the rest without storing it.
            }
        }

        val exception = assertThrows(IOException::class.java) { upload(content) }

        assertMentions507(exception)
    }

    @Test(timeout = TIMEOUT)
    fun aLostConnectionFailsTheUpload() {
        onPut { input, _ -> input.read(ByteArray(1024)) }

        assertThrows(IOException::class.java) { upload(content) }
    }

    @Test(timeout = TIMEOUT)
    fun anEarlySuccessIsAnError() {
        onPut { _, connection ->
            server.answer(connection, "201 Created")
            server.stall()
        }

        assertThrows(IOException::class.java) { upload(content) }
    }

    @Test(timeout = TIMEOUT)
    fun aRefusalFailsClosingWithAnIOException() {
        server.refusePut = { FULL }
        val outputStream = newFile().newOutputStream()
        outputStream.write("content".toByteArray())

        val exception = assertThrows(IOException::class.java) { outputStream.close() }

        assertMentions507(exception)
    }

    @Test(timeout = TIMEOUT)
    fun failingToWriteAndToCloseIsOneError() {
        onPut { _, connection -> server.answer(connection, FULL) }

        assertThrows(IOException::class.java) {
            newFile().newOutputStream().use { it.write(content) }
        }
    }

    @Test(timeout = TIMEOUT)
    fun aRefusedCopyDeletesTheTarget() {
        server.refusePut = { FULL }

        assertThrows(IOException::class.java) {
            server.path("/a.txt").copyTo(server.path("/b.txt"))
        }

        val requests = server.requests
        assertTrue(
            requests.toString(),
            requests.indexOf("DELETE /b.txt") > requests.indexOf("PUT /b.txt")
        )
    }

    @Test(timeout = TIMEOUT)
    fun aForbiddenNewFileIsAccessDenied() {
        server.refusePut = { "403 Forbidden" }

        assertThrows(AccessDeniedException::class.java) {
            newFile().newByteChannel(StandardOpenOption.WRITE, StandardOpenOption.CREATE_NEW)
                .close()
        }
    }

    @Test(timeout = TIMEOUT)
    fun aSlowReplyToAnUploadIsSuccess() {
        server.beforeReply = { if (it == "PUT") Thread.sleep(SLOW_REPLY) }

        upload("content".toByteArray())

        assertEquals("content", server.files["/new.txt"]?.decodeToString())
    }

    @Test(timeout = TIMEOUT)
    fun aSlowReplyToAFolderMoveIsSuccess() {
        server.beforeReply = { if (it == "MOVE") Thread.sleep(SLOW_REPLY) }

        server.path("/src").moveTo(server.path("/dst"))

        assertTrue(server.requests.toString(), "MOVE /src/" in server.requests)
    }

    @Test(timeout = TIMEOUT)
    fun interruptingAnUnansweredMoveDoesNotCopy() {
        val received = CountDownLatch(1)
        server.beforeReply = {
            if (it == "MOVE") {
                received.countDown()
                server.stall()
            }
        }

        val result = interrupt(received) {
            server.path("/a.txt").moveTo(server.path("/b.txt"))
        }

        assertTrue(result.exception.toString(), result.exception is IOException)
        assertTrue(server.requests.toString(), server.requests.none { it.startsWith("PUT ") })
    }

    @Test(timeout = TIMEOUT)
    fun interruptingClosingAnUnansweredUploadStopsIt() {
        val received = CountDownLatch(1)
        server.beforeReply = {
            if (it == "PUT") {
                received.countDown()
                server.stall()
            }
        }
        val outputStream = newFile().newOutputStream()
        outputStream.write("content".toByteArray())

        val result = interrupt(received) { outputStream.close() }

        assertTrue(result.exception.toString(), result.exception is InterruptedIOException)
        assertFalse(result.isInterrupted)
    }

    @Test(timeout = TIMEOUT)
    fun interruptingWritingDoesNotCompleteTheUpload() {
        val received = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val drained = CountDownLatch(1)
        var tail = ""
        var length = 0L
        onPut { input, _ ->
            received.countDown()
            resume.await()
            val buffer = ByteArray(8192)
            try {
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) {
                        break
                    }
                    length += read
                    tail = (tail + String(buffer, 0, read, Charsets.ISO_8859_1)).takeLast(5)
                }
            } finally {
                drained.countDown()
            }
        }
        val outputStream = newFile().newOutputStream()
        var closeException: Throwable? = null

        val result = interrupt(received) {
            try {
                outputStream.write(content)
            } finally {
                closeException = runCatching { outputStream.close() }.exceptionOrNull()
            }
        }
        resume.countDown()

        assertTrue(result.exception.toString(), result.exception is InterruptedIOException)
        assertTrue(closeException.toString(), closeException is InterruptedIOException)
        assertFalse(result.isInterrupted)
        assertTrue(drained.await(5, TimeUnit.SECONDS))
        assertTrue("$length", length < content.size)
        // No last chunk.
        assertFalse(tail == "0\r\n\r\n")
    }

    @Test(timeout = TIMEOUT)
    fun aSlowReplyToAFolderDeletionIsSuccess() {
        server.beforeReply = { if (it == "DELETE") Thread.sleep(SLOW_REPLY) }

        server.path("/src").delete()

        assertTrue(server.requests.toString(), "DELETE /src/" in server.requests)
    }

    @Test(timeout = TIMEOUT)
    fun interruptingACopyEndsEvenIfTheCleanUpIsUnanswered() {
        val received = CountDownLatch(1)
        server.beforeReply = {
            if (it == "PUT") {
                received.countDown()
            }
            if (it == "PUT" || it == "DELETE") {
                server.stall()
            }
        }

        val result = interrupt(received, 25_000) {
            server.path("/a.txt").copyTo(server.path("/b.txt"))
        }

        assertTrue(result.exception.toString(), result.exception is IOException)
        assertTrue(server.requests.toString(), "DELETE /b.txt" in server.requests)
    }

    @Test(timeout = TIMEOUT)
    fun anUnansweredPropfindStillTimesOut() {
        server.beforeReply = { if (it == "PROPFIND") server.stall() }
        val start = System.nanoTime()

        assertThrows(IOException::class.java) { upload("content".toByteArray()) }

        val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)
        assertTrue("$seconds s", seconds in 9..30)
    }

    private fun newFile() = server.path("/new.txt")

    private fun upload(bytes: ByteArray) {
        newFile().newOutputStream().use { it.write(bytes) }
    }

    private fun onPut(handle: (InputStream, Socket) -> Unit) {
        server.takeOver = { method, input, connection ->
            (method == "PUT").also { if (it) handle(input, connection) }
        }
    }

    private fun assertMentions507(exception: Throwable) {
        val messages = generateSequence(exception) { it.cause }.joinToString { "$it" }
        assertTrue(messages, "507" in messages)
    }

    private class Result(val exception: Throwable?, val isInterrupted: Boolean)

    /** Interrupts [block] shortly after [received] and expects it to end within [millis]. */
    private fun interrupt(
        received: CountDownLatch,
        millis: Long = 5000,
        block: () -> Unit
    ): Result {
        var result: Result? = null
        val worker = thread(isDaemon = true) {
            val exception = runCatching(block).exceptionOrNull()
            result = Result(exception, Thread.currentThread().isInterrupted)
        }
        assertTrue(received.await(10, TimeUnit.SECONDS))
        // Lets the caller block.
        Thread.sleep(1000)
        worker.interrupt()
        worker.join(millis)
        assertFalse("Still running", worker.isAlive)
        return result!!
    }

    private companion object {
        const val TIMEOUT = 60_000L

        const val SLOW_REPLY = 12_000L

        const val FULL = "507 Insufficient Storage"
    }
}
