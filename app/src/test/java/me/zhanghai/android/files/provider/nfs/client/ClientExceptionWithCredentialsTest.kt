/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.system.OsConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric, not a plain JVM test: the JVM stubs of [OsConstants] are all 0, so EACCES, EPERM
 * and ENOENT could not be told apart there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClientExceptionWithCredentialsTest {
    @Test
    fun accessErrorsGetANewExceptionWithTheIdentityAndKeepTheChain() {
        for (errno in listOf(OsConstants.EACCES, OsConstants.EPERM)) {
            val original = ClientException(errno, "NFS3ERR_ACCES(-13)")
            val first = RuntimeException("first attempt")
            original.addSuppressed(first)

            val result = original.withCredentials(65534, 100)

            assertNotSame(original, result)
            assertEquals(errno, result.errno)
            assertEquals("NFS3ERR_ACCES(-13) (as UID 65534, GID 100)", result.message)
            assertEquals(listOf<Throwable>(first), result.suppressed.toList())
            assertTrue(original.stackTrace.contentEquals(result.stackTrace))
            assertNull(result.cause)
        }
    }

    @Test
    fun theCauseOfTheOriginalIsKept() {
        val cause = java.io.IOException("socket")
        val original = ClientException(OsConstants.EACCES, "denied").apply { initCause(cause) }

        assertSame(cause, original.withCredentials(1, 2).cause)
    }

    @Test
    fun otherErrorsComeBackAsTheSameObject() {
        for (errno in listOf(OsConstants.ENOENT, OsConstants.EIO)) {
            val original = ClientException(errno, "something")

            assertSame(original, original.withCredentials(1, 2))
            assertEquals("something", original.message)
        }
    }

    @Test
    fun withoutAMessageOnlyTheIdentityIsLeft() {
        val result = ClientException(OsConstants.EACCES, null).withCredentials(7, 8)

        assertEquals("(as UID 7, GID 8)", result.message)
    }
}
