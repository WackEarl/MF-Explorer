package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.ProgressListener
import com.hierynomus.smbj.common.SMBRuntimeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InterruptedIOException

class SmbServerCopyTest {
    private val requests = mutableListOf<List<ServerCopyChunk>>()
    private var progress = 0L

    @Test(timeout = TIMEOUT)
    fun copiesAnEmptyFileWithoutAnyRequest() {
        assertTrue(copyInServerChunks(0, null) { throw AssertionError("Not expected") })
    }

    @Test(timeout = TIMEOUT)
    fun copiesEverythingWithDefaultLimits() {
        assertTrue(copy(40 * MIB + 1) { written(it) })

        assertEquals(listOf(16, 16, 9), requests.map { it.size })
        assertEquals(40 * MIB + 1, progress)
        assertContiguous(40 * MIB + 1)
    }

    @Test(timeout = TIMEOUT)
    fun adoptsTheLimitsOfTheServerOnceAndCopiesEverything() {
        assertTrue(
            copy(4 * MIB) {
                if (requests.size == 1) limits(2, MIB / 2, MIB) else written(it)
            }
        )

        assertEquals(4 * MIB, progress)
        assertTrue(requests.drop(1).all { chunks -> chunks.size == 2 })
        assertTrue(requests.drop(1).flatten().all { it.length == MIB / 2 })
        requests.removeAt(0)
        assertContiguous(4 * MIB)
    }

    @Test(timeout = TIMEOUT)
    fun failsWhenTheServerRejectsItsOwnLimits() {
        assertThrows(SMBRuntimeException::class.java) { copy(MIB) { limits(1, MIB, MIB) } }

        assertEquals(2, requests.size)
    }

    @Test(timeout = TIMEOUT)
    fun failsOnALimitOfZero() {
        for (result in listOf(limits(0, MIB, MIB), limits(1, 0, MIB), limits(1, MIB, 0))) {
            requests.clear()

            assertThrows(SMBRuntimeException::class.java) { copy(MIB) { result } }

            assertEquals(1, requests.size)
        }
    }

    @Test(timeout = TIMEOUT)
    fun doesNotExceedTheDefaultLimits() {
        val huge = 1L shl 31

        // Small chunks as well, so that the number of chunks is not limited by the request size.
        for (chunkSize in listOf(huge, MIB / 4)) {
            requests.clear()

            assertTrue(
                copy(40 * MIB) {
                    if (requests.size == 1) limits(huge, chunkSize, huge) else written(it)
                }
            )

            assertTrue(requests.all { it.size <= 16 })
            assertTrue(requests.flatten().all { it.length <= MIB })
        }
    }

    @Test(timeout = TIMEOUT)
    fun failsWhenNothingIsWritten() {
        assertThrows(SMBRuntimeException::class.java) { copy(MIB) { success(0) } }

        assertEquals(1, requests.size)
    }

    @Test(timeout = TIMEOUT)
    fun failsWhenMoreThanRequestedIsWritten() {
        assertThrows(SMBRuntimeException::class.java) { copy(MIB) { success(MIB + 1) } }
    }

    @Test(timeout = TIMEOUT)
    fun fallsBackWhenTheServerCannotCopy() {
        for (status in UNSUPPORTED) {
            assertFalse(copy(MIB) { throw error(status) })
        }
        assertEquals(0, progress)
    }

    @Test(timeout = TIMEOUT)
    fun fallsBackWhenTheResumeKeyIsNotSupported() {
        for (status in UNSUPPORTED) {
            assertFalse(copyInServerChunks(MIB, null) { throw error(status) })
        }
    }

    @Test(timeout = TIMEOUT)
    fun failsWhenCopyingStopsBeingSupportedHalfway() {
        assertThrows(SMBApiException::class.java) {
            copy(32 * MIB) {
                if (requests.size == 1) written(it) else throw error(UNSUPPORTED.first())
            }
        }
    }

    @Test(timeout = TIMEOUT)
    fun failsOnOtherErrors() {
        assertThrows(SMBApiException::class.java) {
            copy(MIB) { throw error(NtStatus.STATUS_ACCESS_DENIED.value) }
        }
        assertThrows(SMBApiException::class.java) {
            copyInServerChunks(MIB, null) { throw error(NtStatus.STATUS_ACCESS_DENIED.value) }
        }
    }

    @Test(timeout = TIMEOUT)
    fun canBeCancelledBetweenRequests() {
        assertThrows(InterruptedIOException::class.java) {
            copy(32 * MIB) {
                Thread.currentThread().interrupt()
                written(it)
            }
        }

        assertEquals(1, requests.size)
    }

    private fun copy(
        length: Long,
        answer: (List<ServerCopyChunk>) -> ServerCopyResult
    ): Boolean =
        copyInServerChunks(length, ProgressListener { copied, _ -> progress = copied }) {
            { chunks: List<ServerCopyChunk> ->
                requests.add(chunks)
                // Ends a loop that would otherwise run forever.
                check(requests.size <= MAX_REQUESTS) { "Too many requests" }
                answer(chunks)
            }
        }

    private fun assertContiguous(length: Long) {
        var offset = 0L
        for (chunk in requests.flatten()) {
            assertEquals(offset, chunk.offset)
            offset += chunk.length
        }
        assertEquals(length, offset)
    }

    private fun written(chunks: List<ServerCopyChunk>): ServerCopyResult =
        success(chunks.sumOf { it.length })

    private fun success(totalBytesWritten: Long): ServerCopyResult =
        ServerCopyResult(NtStatus.STATUS_SUCCESS.value, 1, 0, totalBytesWritten)

    private fun limits(chunks: Long, chunkSize: Long, requestSize: Long): ServerCopyResult =
        ServerCopyResult(
            NtStatus.STATUS_INVALID_PARAMETER.value, chunks, chunkSize, requestSize
        )

    private fun error(status: Long): SMBApiException =
        SMBApiException(status, SMB2MessageCommandCode.SMB2_IOCTL, null)

    private companion object {
        const val TIMEOUT = 10_000L
        const val MIB = 1024 * 1024L
        const val MAX_REQUESTS = 100

        val UNSUPPORTED = listOf(
            NtStatus.STATUS_NOT_SUPPORTED.value, STATUS_INVALID_DEVICE_REQUEST
        )
    }
}
