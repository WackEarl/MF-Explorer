/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.NoSuchFileException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CopyMoveScaffoldTest {
    @After
    fun clearInterrupt() {
        Thread.interrupted()
    }

    private fun options(
        replaceExisting: Boolean = false,
        copyAttributes: Boolean = false,
        atomicMove: Boolean = false,
        noFollowLinks: Boolean = false,
        progress: ((Long) -> Unit)? = null
    ) = CopyOptions(replaceExisting, copyAttributes, atomicMove, noFollowLinks, 0L, progress)

    // forMoveOf

    @Test
    fun onlyTheMoveOfADirectoryBecomesAtomic() {
        val progress: (Long) -> Unit = {}
        val options = options(
            replaceExisting = true, copyAttributes = true, noFollowLinks = true,
            progress = progress
        )

        assertSame(options, options.forMoveOf(isDirectory = false))
        val forDirectory = options.forMoveOf(isDirectory = true)
        assertTrue(forDirectory.atomicMove)
        assertTrue(forDirectory.replaceExisting)
        assertTrue(forDirectory.copyAttributes)
        assertTrue(forDirectory.noFollowLinks)
        assertEquals(options.progressIntervalMillis, forDirectory.progressIntervalMillis)
        assertSame(progress, forDirectory.progressListener)
    }

    // checkExistingTarget

    @Test
    fun missingTargetNeedsNoDecision() {
        val progress = mutableListOf<Long>()
        val done = checkExistingTarget("a", "b", false, 10, options(progress = { progress += it }))
        assertFalse(done)
        assertTrue(progress.isEmpty())
    }

    @Test
    fun sameExistingPathIsDoneAndReportsItsSize() {
        val progress = mutableListOf<Long>()
        val done = checkExistingTarget("a", "a", true, 10, options(progress = { progress += it }))
        assertTrue(done)
        assertEquals(listOf(10L), progress)
    }

    @Test
    fun sameExistingPathIsDoneEvenWithoutProgressListener() {
        assertTrue(checkExistingTarget("a", "a", true, 10, options()))
    }

    @Test
    fun existingTargetWithoutReplaceFails() {
        try {
            checkExistingTarget("a", "b", true, 10, options(replaceExisting = false))
            fail("Expected FileAlreadyExistsException")
        } catch (e: FileAlreadyExistsException) {
            assertEquals("a", e.file)
            assertEquals("b", e.otherFile)
        }
    }

    @Test
    fun sameFileOverridesThePathComparison() {
        val progress = mutableListOf<Long>()
        val options = options(progress = { progress += it })
        assertTrue(checkExistingTarget("a", "b", true, 10, options) { true })
        assertEquals(listOf(10L), progress)
        assertFalse(
            checkExistingTarget("a", "a", true, 10, options(replaceExisting = true)) { false }
        )
    }

    @Test
    fun sameFileIsNotAskedWhenTheTargetIsMissing() {
        assertFalse(
            checkExistingTarget("a", "a", false, 10, options()) { fail("asked"); true }
        )
    }

    @Test
    fun existingTargetWithReplaceContinues() {
        assertFalse(checkExistingTarget("a", "b", true, 10, options(replaceExisting = true)))
    }

    // tempCopyFileName

    @Test
    fun tempCopyNameIsHiddenSiblingOfTheFileName() {
        val name = tempCopyFileName("photo.jpg".toByteString()).toString()
        assertTrue(name, Regex("""\.photo\.jpg\.mftmp\d+""").matches(name))
    }

    @Test
    fun tempCopyNameWithoutFileNameStillWorks() {
        val name = tempCopyFileName(null).toString()
        assertTrue(name, Regex("""\.\.mftmp\d+""").matches(name))
    }

    // copyStreams

    /** A store with a final target and a temp location, like a remote file system. */
    private class FakeStreamCopy(
        private val sourceBytes: ByteArray,
        val existingTarget: ByteArray? = null,
        private val failReadAfter: Int = -1,
        private val interruptAfter: Int = -1,
        private val failOpenTarget: Boolean = false,
        private val failCommit: Boolean = false,
        private val failSourceClose: Boolean = false,
        private val failTargetClose: Boolean = false,
        /** Like NFS: written bytes reach the store only when the target is closed. */
        private val bufferUntilClose: Boolean = false,
        /** Bytes the store loses, like a short write that reported no error. */
        private val lostBytes: Int = 0
    ) : StreamCopy {
        val events = mutableListOf<String>()
        var target: ByteArray? = existingTarget
        var temp: ByteArray? = null
        private val writePathIsTemp = existingTarget != null

        val sourceStream = object : ByteArrayInputStream(sourceBytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (failReadAfter >= 0 && pos >= failReadAfter) {
                    throw IOException("read failed")
                }
                val size = super.read(b, off, minOf(len, 4))
                if (interruptAfter >= 0 && pos >= interruptAfter) {
                    Thread.currentThread().interrupt()
                }
                return size
            }

            override fun close() {
                events += "closeSource"
                if (failSourceClose) {
                    throw IOException("source close failed")
                }
            }
        }

        override fun openSource(): InputStream = sourceStream

        override fun openTarget(): OutputStream {
            if (failOpenTarget) {
                throw IOException("open failed")
            }
            events += "openTarget"
            return object : ByteArrayOutputStream() {
                override fun close() {
                    events += "closeTarget"
                    if (failTargetClose) {
                        throw IOException("target close failed")
                    }
                    if (bufferUntilClose) {
                        store()
                    }
                }

                override fun flush() {
                    if (!bufferUntilClose) {
                        store()
                    }
                }

                private fun store() {
                    if (writePathIsTemp) temp = toByteArray() else target = toByteArray()
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    super.write(b, off, len)
                    flush()
                }
            }
        }

        override fun commit() {
            events += "commit"
            if (failCommit) {
                throw IOException("commit failed")
            }
            if (writePathIsTemp) {
                target = temp
                temp = null
            }
        }

        override fun discard() {
            events += "discard"
            if (writePathIsTemp) temp = null else target = null
        }

        override fun writtenSize(): Long =
            ((if (writePathIsTemp) temp else target)?.size?.toLong() ?: 0L) - lostBytes

        override fun sourceCloseFailed(e: IOException) = IOException("translated source", e)

        override fun targetCloseFailed(e: IOException) = IOException("translated target", e)
    }

    private val data = "0123456789abcdef".toByteArray()

    @Test
    fun copiesBytesAndReportsProgress() {
        val progress = mutableListOf<Long>()
        val copy = FakeStreamCopy(data)
        copyStreams(copy, options(progress = { progress += it }))
        assertArrayEquals(data, copy.target)
        assertEquals(data.size.toLong(), progress.sum())
        // In this order: the target is complete before it is committed.
        assertEquals(listOf("openTarget", "closeTarget", "commit", "closeSource"), copy.events)
        assertFalse("discard" in copy.events)
    }

    /** Review of #113: on NFS the last buffer is written on close, which came after the rename. */
    @Test
    fun aTargetThatWritesItsLastBytesOnCloseIsCompleteWhenCommitted() {
        val copy = FakeStreamCopy(data, existingTarget = "old".toByteArray(), bufferUntilClose = true)
        copyStreams(copy, options(replaceExisting = true))
        assertArrayEquals(data, copy.target)
        assertNull(copy.temp)
    }

    @Test
    fun aShortTargetIsDiscardedAndTheOriginalIsKept() {
        val old = "old".toByteArray()
        val copy = FakeStreamCopy(data, existingTarget = old, lostBytes = 4)
        try {
            copyStreams(copy, options(replaceExisting = true))
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("Incomplete copy: 12 of 16 bytes written", e.message)
        }
        assertArrayEquals(old, copy.target)
        assertNull(copy.temp)
        assertFalse("commit" in copy.events)
        assertTrue("closeSource" in copy.events)
    }

    @Test
    fun aTargetThatCannotBeClosedIsDiscardedAndTheOriginalIsKept() {
        val old = "old".toByteArray()
        val copy = FakeStreamCopy(
            data, existingTarget = old, failTargetClose = true, bufferUntilClose = true
        )
        try {
            copyStreams(copy, options(replaceExisting = true))
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("translated target", e.message)
        }
        assertArrayEquals(old, copy.target)
        assertNull(copy.temp)
        assertFalse("commit" in copy.events)
        assertTrue("discard" in copy.events)
        assertTrue("closeSource" in copy.events)
    }

    @Test
    fun replacesExistingTargetOnlyAfterTheCopyFinished() {
        val old = "old".toByteArray()
        val copy = FakeStreamCopy(data, existingTarget = old)
        copyStreams(copy, options(replaceExisting = true))
        assertArrayEquals(data, copy.target)
        assertNull(copy.temp)
    }

    @Test
    fun failedCopyDiscardsPartialTargetAndKeepsOriginalError() {
        val copy = FakeStreamCopy(data, failReadAfter = 8)
        try {
            copyStreams(copy, options())
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("read failed", e.message)
        }
        assertNull(copy.target)
        assertTrue("discard" in copy.events)
        assertTrue("closeSource" in copy.events)
        assertTrue("closeTarget" in copy.events)
    }

    @Test
    fun failedCopyOverExistingTargetKeepsTheOldFile() {
        val old = "old".toByteArray()
        val copy = FakeStreamCopy(data, existingTarget = old, failReadAfter = 8)
        try {
            copyStreams(copy, options(replaceExisting = true))
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("read failed", e.message)
        }
        assertArrayEquals(old, copy.target)
        assertNull(copy.temp)
    }

    @Test
    fun interruptedCopyDiscardsPartialTargetAndThrowsInterruptedIOException() {
        val copy = FakeStreamCopy(data, interruptAfter = 8)
        try {
            copyStreams(copy, options())
            fail("Expected InterruptedIOException")
        } catch (e: InterruptedIOException) {
            // Expected.
        }
        assertNull(copy.target)
        assertTrue("discard" in copy.events)
        assertTrue("closeSource" in copy.events)
    }

    @Test
    fun failedCommitDiscardsAndClosesBothStreams() {
        val copy = FakeStreamCopy(data, existingTarget = "old".toByteArray(), failCommit = true)
        try {
            copyStreams(copy, options(replaceExisting = true))
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("commit failed", e.message)
        }
        assertArrayEquals("old".toByteArray(), copy.target)
        assertNull(copy.temp)
        assertTrue("closeSource" in copy.events)
        assertTrue("closeTarget" in copy.events)
    }

    @Test
    fun failingToOpenTheTargetStillClosesTheSource() {
        val copy = FakeStreamCopy(data, failOpenTarget = true)
        try {
            copyStreams(copy, options())
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("open failed", e.message)
        }
        assertEquals(listOf("closeSource"), copy.events)
    }

    @Test
    fun closeFailureDuringACopyFailureDoesNotHideTheCopyFailure() {
        val copy = FakeStreamCopy(
            data, failReadAfter = 8, failSourceClose = true, failTargetClose = true
        )
        try {
            copyStreams(copy, options())
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("read failed", e.message)
            assertEquals(
                setOf("source close failed", "target close failed"),
                e.suppressed.map { it.message }.toSet()
            )
        }
        assertTrue("discard" in copy.events)
    }

    @Test
    fun targetCloseFailureAfterSuccessIsReportedTranslated() {
        val copy = FakeStreamCopy(data, failTargetClose = true)
        try {
            copyStreams(copy, options())
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("translated target", e.message)
            assertEquals("target close failed", e.cause?.message)
        }
        // Not committed: the last bytes may be missing.
        assertFalse("commit" in copy.events)
        assertTrue("discard" in copy.events)
        assertNull(copy.target)
    }

    @Test
    fun sourceCloseFailureAfterSuccessIsReportedTranslated() {
        val copy = FakeStreamCopy(data, failSourceClose = true)
        try {
            copyStreams(copy, options())
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("translated source", e.message)
        }
        assertArrayEquals(data, copy.target)
    }

    // moveByRenameOrCopy

    private class FakeMove(
        private val renameResult: Boolean = true,
        private val renameFailure: IOException? = null,
        private val deleteSourceFailure: Exception? = null,
        private val deleteTargetFailure: Exception? = null,
        private val sourceExistsResult: Boolean = true,
        private val sourceExistsFailure: Exception? = null
    ) : Move {
        val events = mutableListOf<String>()
        var copyOptions: CopyOptions? = null

        override fun rename(): Boolean {
            events += "rename"
            renameFailure?.let { throw it }
            return renameResult
        }

        override fun copy(copyOptions: CopyOptions) {
            events += "copy"
            this.copyOptions = copyOptions
        }

        override fun deleteSource() {
            events += "deleteSource"
            deleteSourceFailure?.let { throw it }
        }

        override fun sourceExists(): Boolean {
            events += "sourceExists"
            sourceExistsFailure?.let { throw it }
            return sourceExistsResult
        }

        override fun deleteTarget() {
            events += "deleteTarget"
            deleteTargetFailure?.let { throw it }
        }
    }

    @Test
    fun renameIsTheFastPathAndReportsTheSize() {
        val progress = mutableListOf<Long>()
        val move = FakeMove(renameResult = true)
        moveByRenameOrCopy(move, options(progress = { progress += it }), 42)
        assertEquals(listOf("rename"), move.events)
        assertEquals(listOf(42L), progress)
    }

    @Test
    fun failedRenameFallsBackToCopyThenDeletesTheSource() {
        val progress: (Long) -> Unit = {}
        val move = FakeMove(renameResult = false)
        moveByRenameOrCopy(
            move, options(replaceExisting = true, progress = progress), 42
        )
        assertEquals(listOf("rename", "copy", "deleteSource"), move.events)
        val fallback = move.copyOptions!!
        assertTrue(fallback.replaceExisting)
        assertTrue(fallback.copyAttributes)
        assertFalse(fallback.atomicMove)
        assertTrue(fallback.noFollowLinks)
        assertSame(progress, fallback.progressListener)
    }

    @Test
    fun fallbackCopyOnlyReplacesWhenTheMoveMayReplace() {
        val move = FakeMove(renameResult = false)
        moveByRenameOrCopy(move, options(replaceExisting = false), 1)
        assertFalse(move.copyOptions!!.replaceExisting)
    }

    @Test
    fun fallbackReplaceExistingCanBeForced() {
        val move = FakeMove(renameResult = false)
        moveByRenameOrCopy(move, options(replaceExisting = false), 1, fallbackReplaceExisting = true)
        assertTrue(move.copyOptions!!.replaceExisting)
    }

    @Test
    fun renameFailureOfAnAtomicMoveIsThrownWithoutCopying() {
        val failure = IOException("rename failed")
        val move = FakeMove(renameFailure = failure)
        try {
            moveByRenameOrCopy(move, options(atomicMove = true), 1)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertSame(failure, e)
        }
        assertEquals(listOf("rename"), move.events)
    }

    @Test
    fun atomicMoveNeverFallsBackToCopying() {
        val move = FakeMove(renameResult = false)
        try {
            moveByRenameOrCopy(move, options(atomicMove = true), 1)
            fail("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            // Expected.
        }
        assertEquals(listOf("rename"), move.events)
    }

    @Test
    fun failedCopyFallbackKeepsTheSourceAndDeletesNothing() {
        val move = object : Move by FakeMove(renameResult = false) {
            override fun copy(copyOptions: CopyOptions) {
                throw IOException("copy failed")
            }
        }
        try {
            moveByRenameOrCopy(move, options(), 1)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertEquals("copy failed", e.message)
        }
    }

    @Test
    fun failedSourceDeleteRollsBackTheCopyAndThrows() {
        val failure = IOException("delete failed")
        val move = FakeMove(renameResult = false, deleteSourceFailure = failure)
        try {
            moveByRenameOrCopy(move, options(), 1)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertSame(failure, e)
        }
        assertEquals(
            listOf("rename", "copy", "deleteSource", "sourceExists", "deleteTarget"), move.events
        )
    }

    @Test
    fun aSourceThatIsGoneAfterAFailedDeleteCountsAsMoved() {
        val move = FakeMove(
            renameResult = false, deleteSourceFailure = IOException("reply lost"),
            sourceExistsResult = false
        )

        moveByRenameOrCopy(move, options(), 1)

        assertEquals(listOf("rename", "copy", "deleteSource", "sourceExists"), move.events)
    }

    @Test
    fun aFailedSourceLookupKeepsTheCopy() {
        assertFailedSourceLookupKeepsTheCopy(IOException("lookup failed"))
    }

    @Test
    fun anUnsupportedSourceLookupKeepsTheCopy() {
        assertFailedSourceLookupKeepsTheCopy(UnsupportedOperationException("no lookup"))
    }

    private fun assertFailedSourceLookupKeepsTheCopy(lookupFailure: Exception) {
        val failure = IOException("delete failed")
        val move = FakeMove(
            renameResult = false, deleteSourceFailure = failure,
            sourceExistsFailure = lookupFailure
        )

        val thrown = runCatching { moveByRenameOrCopy(move, options(), 10) }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf<Throwable>(lookupFailure), failure.suppressed.toList())
        assertEquals(listOf("rename", "copy", "deleteSource", "sourceExists"), move.events)
    }

    @Test
    fun failedRollbackIsSuppressedOnTheSourceDeleteFailure() {
        val failure = IOException("delete failed")
        val rollbackFailure = IOException("rollback failed")
        val move = FakeMove(
            renameResult = false, deleteSourceFailure = failure,
            deleteTargetFailure = rollbackFailure
        )
        try {
            moveByRenameOrCopy(move, options(), 1)
            fail("Expected IOException")
        } catch (e: IOException) {
            assertSame(failure, e)
            assertEquals(listOf<Throwable>(rollbackFailure), e.suppressed.toList())
        }
    }

    @Test
    fun vanishedSourceCountsAsMovedAndKeepsTheCopy() {
        val move = FakeMove(
            renameResult = false, deleteSourceFailure = NoSuchFileException("source")
        )
        moveByRenameOrCopy(move, options(), 1)
        assertEquals(listOf("rename", "copy", "deleteSource"), move.events)
    }

    // A provider that cannot delete, e.g. a read-only one, throws UnsupportedOperationException.

    @Test
    fun anUndeletableSourceRollsBackTheCopy() {
        val failure = UnsupportedOperationException("read-only")
        val move = FakeMove(renameResult = false, deleteSourceFailure = failure)

        val thrown = runCatching { moveByRenameOrCopy(move, options(), 10) }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf("rename", "copy", "deleteSource", "deleteTarget"), move.events)
    }

    @Test
    fun anUndeletableCopyIsAddedToTheFailure() {
        val failure = IOException("source busy")
        val rollback = UnsupportedOperationException("read-only")
        val move = FakeMove(
            renameResult = false, deleteSourceFailure = failure, deleteTargetFailure = rollback
        )

        val thrown = runCatching { moveByRenameOrCopy(move, options(), 10) }.exceptionOrNull()

        assertSame(failure, thrown)
        assertEquals(listOf<Throwable>(rollback), failure.suppressed.toList())
    }
    @Test
    fun requireNotAtomicMoveRejectsAtomicMoveAndAllowsRegularCopy() {
        requireNotAtomicMove(CopyOptions(false, false, false, false, 0, null))
        var threw = false
        try {
            requireNotAtomicMove(CopyOptions(false, false, true, false, 0, null))
        } catch (e: UnsupportedOperationException) {
            threw = true
        }
        assertTrue("expected UnsupportedOperationException for atomicMove", threw)
    }
}
