/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import me.zhanghai.android.files.provider.smb.client.Authority
import me.zhanghai.android.files.provider.smb.createSmbRootPath
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which names a listing may return, and how a path from another file system is resolved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EntryNameTest {
    private val fileSystem = TestFileSystem("one")
    private val otherFileSystem = TestFileSystem("two")
    private val directory = fileSystem.path("/b")
    private val smbDirectory = Authority("192.0.2.1", Authority.DEFAULT_PORT, "u", null)
        .createSmbRootPath().asByteStringListPath()

    @Test
    fun namesThatAreNotASingleEntryAreInvalid() {
        for (name in listOf("", ".", "..", "./x", "a/b", "/x", "a\u0000b")) {
            assertFalse("\"$name\"", name.toByteString().isValidEntryName())
            assertFalse("SMB \"$name\"", smbDirectory.isValidEntryName(name.toByteString()))
        }
    }

    @Test
    fun otherNamesAreValid() {
        for (name in listOf("..x", "a..b", "...", ".x", "B\u00e4ume", "two words", " ")) {
            assertTrue("\"$name\"", name.toByteString().isValidEntryName())
            assertTrue("SMB \"$name\"", smbDirectory.isValidEntryName(name.toByteString()))
        }
    }

    @Test
    fun aBackslashIsOnlyInvalidOnSmb() {
        val name = "a\\b".toByteString()

        assertTrue(directory.isValidEntryName(name))
        assertFalse(smbDirectory.isValidEntryName(name))
    }

    @Test
    fun bytesThatAreNotUtf8StayAsTheyAre() {
        val bytes = byteArrayOf(0x61, 0xFF.toByte(), 0xC3.toByte(), 0x62)

        val names = sequenceOf(ByteString.takeBytes(bytes), "..".toByteString())
            .withValidEntryNames(directory) { it }
            .toList()

        assertEquals(1, names.size)
        assertArrayEquals(bytes, names.single().toBytes())
        assertArrayEquals(
            bytes, directory.resolve(names.single()).fileNameByteString!!.toBytes()
        )
    }

    @Test
    fun theLastListingDecidesWhetherAnEntryIsMissing() {
        sequenceOf("a/b", "c").withValidEntryNames(directory) { it.toByteString() }.toList()
        // An equal path, because a job does not keep the object the listing used.
        assertTrue(fileSystem.path("/b") in OmittedEntries)
        assertFalse(otherFileSystem.path("/b") in OmittedEntries)

        sequenceOf("c").withValidEntryNames(directory) { it.toByteString() }.toList()
        assertFalse(fileSystem.path("/b") in OmittedEntries)
    }

    @Test
    fun aListingThatWasNotReadToTheEndDoesNotClearTheDirectory() {
        sequenceOf("a/b").withValidEntryNames(directory) { it.toByteString() }.toList()

        sequenceOf("c", "a/b").withValidEntryNames(directory) { it.toByteString() }.first()

        assertTrue(directory in OmittedEntries)
        sequenceOf("c").withValidEntryNames(directory) { it.toByteString() }.toList()
    }

    private fun assertNotResolved(target: ByteStringListPath<*>, other: ByteStringListPath<*>) {
        assertThrows("$other", InvalidFileNameException::class.java) {
            target.resolveForeign(other)
        }
    }

    @Test
    fun namesThatAreNotASingleEntryAreNotResolved() {
        for (source in listOf(fileSystem, otherFileSystem)) {
            for (name in listOf("..", ".", "x/./y", "/x", "/")) {
                assertNotResolved(directory, source.path(name))
            }
        }
    }

    @Test
    fun aBackslashIsNotResolvedOnSmb() {
        assertNotResolved(smbDirectory, fileSystem.path("a\\b"))
        assertEquals("/b/a\\b", directory.resolveForeign(otherFileSystem.path("a\\b")).toString())
    }

    @Test
    fun relativePathsAreResolved() {
        for (source in listOf(fileSystem, otherFileSystem)) {
            assertEquals("/b/x/y.txt", directory.resolveForeign(source.path("x/y.txt")).toString())
            assertEquals(directory, directory.resolveForeign(source.path("")))
        }
    }
}
