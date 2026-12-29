/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import at.bitfire.dav4jvm.DavResource
import at.bitfire.dav4jvm.DavResourceAccessor
import at.bitfire.dav4jvm.QuotedStringUtils
import at.bitfire.dav4jvm.ResponseCallback
import at.bitfire.dav4jvm.exception.DavException
import at.bitfire.dav4jvm.exception.HttpException
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.Pipe
import okio.buffer
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Throws(DavException::class, IOException::class)
fun DavResource.getCompat(accept: String, headers: Headers?): InputStream =
    get(accept, headers).closeIfRefused { checkStatus(it) }.body!!.byteStream()

@Throws(DavException::class, IOException::class)
fun DavResource.getRangeCompat(
    accept: String,
    offset: Long,
    size: Int,
    headers: Headers?
): InputStream =
    followRedirects {
        val request = Request.Builder().get().url(location)
        if (headers != null) {
            request.headers(headers)
        }
        request.header("Accept", accept)
        val lastIndex = offset + size - 1
        request.header("Range", "bytes=$offset-$lastIndex")
        httpClient.newCall(request.build()).execute()
    }
        .closeIfRefused {
            checkStatus(it)
            if (it.code != HttpURLConnection.HTTP_PARTIAL) {
                throw HttpException(it)
            }
        }
        .body!!.byteStream()

// This doesn't follow redirects since the request body is one-shot anyway.
@Throws(DavException::class, IOException::class)
fun DavResource.putCompat(
    ifETag: String? = null,
    ifScheduleTag: String? = null,
    ifNoneMatch: Boolean = false,
    headers: Map<String, String> = emptyMap(),
): OutputStream {
    val pipe = Pipe(DEFAULT_BUFFER_SIZE.toLong())
    val isBodySent = AtomicBoolean()
    val body = object : RequestBody() {
        override fun contentType(): MediaType? = null
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.writeAll(pipe.source)
            sink.flush()
            isBodySent.set(true)
        }
    }
    val builder = Request.Builder().put(body).url(location)
    if (ifETag != null) {
        // only overwrite specific version
        builder.header("If-Match", QuotedStringUtils.asQuotedString(ifETag))
    }
    if (ifScheduleTag != null) {
        // only overwrite specific version
        builder.header("If-Schedule-Tag-Match", QuotedStringUtils.asQuotedString(ifScheduleTag))
    }
    if (ifNoneMatch) {
        // don't overwrite anything existing
        builder.header("If-None-Match", "*")
    }
    // Add custom headers
    for ((key, value) in headers) {
        builder.header(key, value)
    }
    val failureRef = AtomicReference<Exception?>()
    val callbackLatch = CountDownLatch(1)
    // Nobody reads from the pipe anymore once the call has ended, so cancel it to release a
    // blocked writer, after the result that the writer is going to throw has been stored.
    fun finish(failure: Exception?) {
        failureRef.set(failure)
        pipe.cancel()
        callbackLatch.countDown()
    }
    val call = httpClient.newCall(builder.build())
    call.enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                finish(e)
            }

            override fun onResponse(call: Call, response: Response) {
                var failure: Exception? = IOException("Upload failed")
                try {
                    response.use { checkStatus(it) }
                    failure = if (isBodySent.get()) {
                        null
                    } else {
                        IOException("HTTP ${response.code} before all content was sent")
                    }
                } catch (e: DavException) {
                    failure = e
                } catch (e: IOException) {
                    failure = e
                } finally {
                    finish(failure)
                }
            }
        }
    )
    return PutOutputStream(pipe, call, callbackLatch, failureRef)
}

/**
 * Writes into the request body of [call]. A failure of the upload is thrown as a plain and new
 * [IOException]: a socket timeout must not look like an interruption, and write() and close()
 * must not throw the same instance, which could then not be added as suppressed to itself.
 */
private class PutOutputStream(
    private val pipe: Pipe,
    private val call: Call,
    private val callbackLatch: CountDownLatch,
    private val failureRef: AtomicReference<Exception?>
) : DelegateOutputStream(pipe.sink.buffer().outputStream()) {
    private var isAborted = false

    override fun write(b: Int) {
        transfer { super.write(b) }
    }

    override fun write(b: ByteArray) {
        transfer { super.write(b) }
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        transfer { super.write(b, off, len) }
    }

    override fun flush() {
        transfer { super.flush() }
    }

    override fun close() {
        try {
            // Closing the sink marks the body as complete even if flushing it failed, so only
            // close after a successful flush.
            transfer {
                super.flush()
                super.close()
            }
        } catch (e: IOException) {
            if (!isAborted) {
                awaitResult()
            }
            throw e
        }
        awaitResult()
    }

    private fun transfer(block: () -> Unit) {
        checkNotAborted()
        try {
            block()
        } catch (e: InterruptedIOException) {
            throw failureRef.get()?.toUploadException() ?: abort(e)
        } catch (e: IOException) {
            throw failureRef.get()?.toUploadException() ?: e
        }
    }

    private fun checkNotAborted() {
        if (isAborted) {
            throw InterruptedIOException("Upload was aborted")
        }
    }

    private fun awaitResult() {
        try {
            callbackLatch.await()
        } catch (e: InterruptedException) {
            throw abort(e)
        }
        failureRef.get()?.let { throw it.toUploadException() }
    }

    // Cancelling the pipe first keeps the body from being completed. The interrupt status is
    // cleared so that the caller can still delete the incomplete file.
    private fun abort(cause: Exception): InterruptedIOException {
        isAborted = true
        pipe.cancel()
        call.cancel()
        Thread.interrupted()
        return InterruptedIOException("Upload was interrupted").apply { initCause(cause) }
    }

    private fun Exception.toUploadException(): IOException = IOException(message, this)
}

private inline fun Response.closeIfRefused(check: (Response) -> Unit): Response {
    var isAccepted = false
    try {
        check(this)
        isAccepted = true
    } finally {
        if (!isAccepted) {
            close()
        }
    }
    return this
}

enum class PatchSupport {
    NONE,
    APACHE,
    SABRE
}

@Throws(DavException::class, IOException::class)
fun DavResource.getPatchSupport(): PatchSupport {
    lateinit var patchSupport: PatchSupport
    options { davCapabilities, response ->
        patchSupport = when {
            response.headers["Server"]?.contains("Apache") == true &&
                "<http://apache.org/dav/propset/fs/1>" in davCapabilities ->
                PatchSupport.APACHE

            "sabredav-partialupdate" in davCapabilities -> PatchSupport.SABRE
            else -> PatchSupport.NONE
        }
    }
    return patchSupport
}

// https://sabre.io/dav/http-patch/
@Throws(DavException::class, IOException::class)
fun DavResource.patchCompat(
    buffer: ByteBuffer,
    offset: Long,
    ifETag: String? = null,
    ifScheduleTag: String? = null,
    ifNoneMatch: Boolean = false,
    callback: ResponseCallback
) {
    followRedirects {
        val builder = Request.Builder()
            .patch(buffer.toRequestBody("application/x-sabredav-partialupdate".toMediaType()))
            .url(location)
        val lastIndex = offset + buffer.remaining() - 1
        builder.header("X-Update-Range", "bytes=$offset-$lastIndex")
        if (ifETag != null) {
            // only overwrite specific version
            builder.header("If-Match", QuotedStringUtils.asQuotedString(ifETag))
        }
        if (ifScheduleTag != null) {
            // only overwrite specific version
            builder.header("If-Schedule-Tag-Match", QuotedStringUtils.asQuotedString(ifScheduleTag))
        }
        if (ifNoneMatch) {
            // don't overwrite anything existing
            builder.header("If-None-Match", "*")
        }
        httpClient.newCall(builder.build()).execute()
    }.use { response ->
        checkStatus(response)
        callback.onResponse(response)
    }
}

@Throws(DavException::class, IOException::class)
fun DavResource.putRangeCompat(
    buffer: ByteBuffer,
    offset: Long,
    ifETag: String? = null,
    ifScheduleTag: String? = null,
    ifNoneMatch: Boolean = false,
    callback: ResponseCallback
) {
    followRedirects {
        val builder = Request.Builder()
            .put(buffer.toRequestBody())
            .url(location)
        val lastIndex = offset + buffer.remaining() - 1
        builder.header("Content-Range", "bytes $offset-$lastIndex/*")
        if (ifETag != null) {
            // only overwrite specific version
            builder.header("If-Match", QuotedStringUtils.asQuotedString(ifETag))
        }
        if (ifScheduleTag != null) {
            // only overwrite specific version
            builder.header("If-Schedule-Tag-Match", QuotedStringUtils.asQuotedString(ifScheduleTag))
        }
        if (ifNoneMatch) {
            // don't overwrite anything existing
            builder.header("If-None-Match", "*")
        }
        httpClient.newCall(builder.build()).execute()
    }.use { response ->
        checkStatus(response)
        callback.onResponse(response)
    }
}

@Throws(HttpException::class)
private fun DavResource.checkStatus(response: Response) {
    DavResourceAccessor.checkStatus(this, response)
}

private fun DavResource.followRedirects(sendRequest: () -> Response): Response =
    DavResourceAccessor.followRedirects(this, sendRequest)

private fun ByteBuffer.toRequestBody(contentType: MediaType? = null): RequestBody {
    val contentLength = remaining().toLong()
    mark()
    return object : RequestBody() {
        override fun contentType() = contentType

        override fun contentLength(): Long = contentLength

        override fun writeTo(sink: BufferedSink) {
            reset()
            sink.write(this@toRequestBody)
        }
    }
}
