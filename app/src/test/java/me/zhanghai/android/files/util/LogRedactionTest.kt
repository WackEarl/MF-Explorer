/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.system.OsConstants
import me.zhanghai.android.files.provider.nfs.client.Authority
import me.zhanghai.android.files.provider.nfs.client.ClientException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LogRedactionTest {
    @Test
    fun aUnixPathIsReplacedAndTheReasonIsKept() {
        val text = LogRedaction.text("Cannot load /img-07.jpg: The NFS server is unreachable")
        assertFalse(text, "/img-07.jpg" in text)
        assertTrue(text, "The NFS server is unreachable" in text)
        assertTrue(text, LogRedaction.PLACEHOLDER in text)
    }

    @Test
    fun aPasswordInAUrlIsNotLogged() {
        val withPassword = LogRedaction.text(
            "Cannot connect to ftp://alice:Secr3t@nas.example.org/data"
        )
        for (private in listOf("alice", "Secr3t", "nas.example.org")) {
            assertFalse("$private in $withPassword", private in withPassword)
        }

        val withoutPassword = LogRedaction.text("Cannot connect to sftp://bob@host:2222/p")
        for (private in listOf("bob", "host")) {
            assertFalse("$private in $withoutPassword", private in withoutPassword)
        }

        // An address without user info is still replaced as before.
        val nfs = LogRedaction.text("Cannot connect to nfs://10.0.0.5:/export")
        assertFalse(nfs, "10.0.0.5" in nfs)
    }

    @Test
    fun aShareUriAndAddressAreReplaced() {
        val text = LogRedaction.text(
            "open failed: nfs://192.168.0.233/private-share/Holiday on NAS.jpg"
        )
        for (private in listOf("192.168", "192.168.0.233", "private-share", "nfs://", "Holiday")) {
            assertFalse("$private in $text", private in text)
        }
    }

    @Test
    fun anNfsAuthorityIsReplaced() {
        val authority = Authority(
            "nas.example", Authority.PORTMAPPER, "/export/photos",
            Authority.DEFAULT_UID, Authority.DEFAULT_GID
        )
        val text = LogRedaction.text("Mounting a new NFS context for $authority")
        assertFalse(text, "nas.example" in text)
        assertFalse(text, "/export/" in text)
        assertFalse(text, "photos" in text)
    }

    @Test
    fun ordinaryErrorTextIsLeftAlone() {
        assertEquals(
            "The NFS server is unreachable",
            LogRedaction.text("The NFS server is unreachable")
        )
        assertEquals("Broken pipe", LogRedaction.text("Broken pipe"))
        assertEquals("NFS transport failure (open files: 3)",
            LogRedaction.text("NFS transport failure (open files: 3)"))
        // A slash in I/O is not a path.
        assertEquals("I/O error", LogRedaction.text("I/O error"))
    }

    @Test
    fun aFileSystemExceptionDoesNotIncludeTheFile() {
        val error = ClientException(OsConstants.ENETUNREACH, "Network is unreachable")
            .toFileSystemException("nfs://nas.example/export/img-07.jpg")
        val text = LogRedaction.exceptionText(error)
        assertFalse(text, "nas.example" in text)
        assertFalse(text, "/export/" in text)
        assertFalse(text, "img-07.jpg" in text)
        assertFalse(text, "nfs://" in text)
        assertTrue(text, "The NFS server is unreachable" in text)
        assertTrue(text, "Exception" in text)
    }

    @Test
    fun copyForLogKeepsTheStackAndHidesTheMessage() {
        val error = IOException("Cannot decode /mnt/user/photos/a.jpg")
        val copy = LogRedaction.copyForLog(error)
        assertEquals(error.stackTrace.toList(), copy.stackTrace.toList())
        val text = copy.toString()
        assertTrue(text, "java.io.IOException" in text)
        assertFalse(text, "/mnt/user" in text)
        assertFalse(text, "photos" in text)
        assertFalse(text, "a.jpg" in text)
    }
}
