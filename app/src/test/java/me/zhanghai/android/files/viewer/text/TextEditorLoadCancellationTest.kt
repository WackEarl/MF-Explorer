/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.util.DataState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.nio.channels.ClosedByInterruptException

/** Issue #288: the text editor does not swallow the cancellation of a load. */
class TextEditorLoadCancellationTest {
    @Test
    fun aCancelledLoadPropagatesTheCancellation() = runBlocking {
        val state = MutableStateFlow<DataState<String>>(DataState.Loading())
        var completedNormally = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            state.loadInto { throw CancellationException("file changed") }
            completedNormally = true
        }
        job.join()

        assertTrue("the load swallowed its cancellation", !completedNormally)
        assertTrue(job.isCancelled)
        assertTrue(state.value is DataState.Loading)
    }

    @Test
    fun anIoErrorAfterCancellationIsNotShownAsAnError() = runBlocking {
        val state = MutableStateFlow<DataState<ByteArray>>(DataState.Loading())
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            state.loadInto {
                // An interrupted read fails with an I/O error, not with a cancellation.
                currentCoroutineContext()[Job]!!.cancel()
                throw ClosedByInterruptException()
            }
        }
        job.join()

        assertTrue("stale error: ${state.value}", state.value is DataState.Loading)
    }

    @Test
    fun aFailedLoadIsAnError() = runBlocking {
        val state = MutableStateFlow<DataState<ByteArray>>(DataState.Loading())
        val error = IOException("File size 2000000 is too large")
        state.loadInto { throw error }

        val value = state.value
        assertTrue(value is DataState.Error)
        assertEquals(error, (value as DataState.Error).throwable)
    }

    @Test
    fun aLoadedValueIsASuccess() = runBlocking {
        val state = MutableStateFlow<DataState<ByteArray>>(DataState.Loading())
        state.loadInto { byteArrayOf(1, 2) }

        assertArrayEquals(byteArrayOf(1, 2), (state.value as DataState.Success).data)
    }
}
