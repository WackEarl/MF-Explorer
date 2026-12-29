/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav.client

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Waits up to 10 minutes for the reply to a request that changes files, because moving a large
 * folder or finishing a large upload can take much longer than the default 10 seconds. Such a
 * request runs on its own thread so that interrupting the caller still cancels it at once.
 *
 * Deleting a file keeps the default: it is how an incomplete upload is removed after it was
 * interrupted, and the user cannot interrupt a second time.
 */
internal class SlowWriteInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response =
        try {
            if (isSlow(chain.request())) {
                proceedSlowly(chain)
            } else {
                chain.proceed(chain.request())
            }
        } catch (e: InterruptedException) {
            // OkHttp can throw this while connecting, but callers only expect an IOException. The
            // status is set again because a failed rename is swallowed and must not be followed
            // by a copy.
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Request was interrupted").apply { initCause(e) }
        }

    // Only the URL of a folder ends with a slash, see Client.delete().
    private fun isSlow(request: Request): Boolean =
        request.method in SLOW_METHODS ||
            request.method == "DELETE" && request.url.encodedPath.endsWith("/")

    private fun proceedSlowly(chain: Interceptor.Chain): Response {
        val slowChain = chain.withReadTimeout(READ_TIMEOUT_MINUTES, TimeUnit.MINUTES)
        val task = ProceedTask { slowChain.proceed(chain.request()) }
        thread(name = "WebDavRequest") { task.run() }
        return try {
            task.get()
        } catch (e: InterruptedException) {
            chain.call().cancel()
            if (!task.cancel(false)) {
                closeResult(task)
            }
            throw e
        } catch (e: ExecutionException) {
            throw e.cause ?: IOException(e)
        }
    }

    private fun closeResult(task: ProceedTask) {
        try {
            task.get().close()
        } catch (ignored: ExecutionException) {
            // There is no response to close.
        }
    }

    /** Closes a response that arrives after the task was cancelled. */
    private class ProceedTask(proceed: () -> Response) : FutureTask<Response>(proceed) {
        override fun set(response: Response) {
            super.set(response)
            if (isCancelled) {
                response.close()
            }
        }
    }

    private companion object {
        val SLOW_METHODS = setOf("PUT", "PATCH", "MOVE")

        const val READ_TIMEOUT_MINUTES = 10
    }
}
