/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * Copies and moves between two providers (e.g. local and NFS) must not lose an existing target
 * when the copy fails, like the temp-file commit of the remote providers (#136).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForeignCopyMoveTest {
    private val local = TestFileSystem("test-local")
    private val remote = TestFileSystem("test-remote")

    private val sourceContent = "new content ".repeat(2000)
    private val oldTargetContent = "old target content"

    private fun breakReadsAfter(fileSystem: TestFileSystem, bytes: Long) {
        fileSystem.onRead = { _, readSoFar ->
            if (readSoFar >= bytes) {
                throw IOException("read failed midway")
            }
        }
    }

    private fun leftovers(fileSystem: TestFileSystem): List<String> =
        fileSystem.files().filter { ".mftmp" in it }

    private fun assertFails(block: () -> Unit) {
        try {
            block()
            fail("Expected the operation to fail")
        } catch (e: IOException) {
            // Expected.
        }
    }

    @Test
    fun failedCopyKeepsTheExistingTarget() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)
        breakReadsAfter(local, 8192)

        assertFails { source.copyTo(target, StandardCopyOption.REPLACE_EXISTING) }

        assertEquals(oldTargetContent, remote.content("/dst/photo.jpg"))
        assertEquals(sourceContent, local.content("/src/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun failedMoveKeepsTheSourceAndTheExistingTarget() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)
        breakReadsAfter(local, 8192)

        assertFails { source.moveTo(target, StandardCopyOption.REPLACE_EXISTING) }

        assertEquals(sourceContent, local.content("/src/photo.jpg"))
        assertEquals(oldTargetContent, remote.content("/dst/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun copyReplacesTheExistingTargetAndLeavesNoTemporaryFile() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)

        source.copyTo(target, StandardCopyOption.REPLACE_EXISTING)

        assertEquals(sourceContent, remote.content("/dst/photo.jpg"))
        assertEquals(sourceContent, local.content("/src/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
        assertFalse("the old target must not be deleted before the copy",
            remote.operations.any { it == "delete /dst/photo.jpg" })
    }

    @Test
    fun moveReplacesTheExistingTargetAndRemovesTheSource() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)

        source.moveTo(target, StandardCopyOption.REPLACE_EXISTING)

        assertEquals(sourceContent, remote.content("/dst/photo.jpg"))
        assertFalse(local.exists("/src/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun moveKeepsTheCopyWhenDeletingRemovedTheSourceAndThenFailed() {
        val source = local.file("/src/photo.jpg", sourceContent)
        remote.directory("/dst")
        local.onDelete = { path ->
            local.onDelete = null
            local.path(path).delete()
            throw IOException("reply lost")
        }

        source.moveTo(remote.path("/dst/photo.jpg"))

        assertEquals(sourceContent, remote.content("/dst/photo.jpg"))
        assertFalse(local.exists("/src/photo.jpg"))
    }

    @Test
    fun moveRemovesTheCopyWhenTheSourceCouldNotBeDeleted() {
        val source = local.file("/src/photo.jpg", sourceContent)
        remote.directory("/dst")
        local.onDelete = { throw IOException("delete failed") }

        assertFails { source.moveTo(remote.path("/dst/photo.jpg")) }

        assertFalse(remote.exists("/dst/photo.jpg"))
        assertEquals(sourceContent, local.content("/src/photo.jpg"))
    }

    @Test
    fun moveKeepsBothWhenItCannotTellWhetherTheSourceIsStillThere() {
        val source = local.file("/src/photo.jpg", sourceContent)
        remote.directory("/dst")
        local.onDelete = {
            local.onReadAttributes = { throw IOException("lookup failed") }
            throw IOException("delete failed")
        }

        assertFails { source.moveTo(remote.path("/dst/photo.jpg")) }

        assertEquals(sourceContent, remote.content("/dst/photo.jpg"))
        assertEquals(sourceContent, local.content("/src/photo.jpg"))
    }

    @Test
    fun moveOfAFolderFailsAndKeepsItsContent() {
        val source = local.directory("/src/folder")
        local.file("/src/folder/photo.jpg", sourceContent)
        local.deletesRecursively = true
        remote.directory("/dst")

        assertFails { source.moveTo(remote.path("/dst/folder")) }

        assertEquals(sourceContent, local.content("/src/folder/photo.jpg"))
        assertTrue(local.exists("/src/folder"))
        assertFalse(remote.exists("/dst/folder"))
        assertEquals(emptyList<String>(), remote.operations)
    }

    @Test
    fun copyToAMissingTargetWritesItDirectly() {
        val source = local.file("/src/photo.jpg", sourceContent)
        remote.directory("/dst")
        val target = remote.path("/dst/photo.jpg")

        source.copyTo(target)

        assertEquals(sourceContent, remote.content("/dst/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun copyOntoAnExistingTargetWithoutReplaceFails() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)

        try {
            source.copyTo(target)
            fail("copied over an existing file")
        } catch (e: FileAlreadyExistsException) {
            // Expected.
        }
        assertEquals(oldTargetContent, remote.content("/dst/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun failedCopyToAMissingTargetLeavesNothingBehind() {
        val source = local.file("/src/photo.jpg", sourceContent)
        remote.directory("/dst")
        val target = remote.path("/dst/photo.jpg")
        breakReadsAfter(local, 8192)

        assertFails { source.copyTo(target) }

        assertFalse(remote.exists("/dst/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun providerWhoseMoveDoesNotReplaceGetsTheTargetBackedUpAndReplaced() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)
        remote.moveReplacesExisting = false

        source.copyTo(target, StandardCopyOption.REPLACE_EXISTING)

        assertEquals(sourceContent, remote.content("/dst/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
    }

    @Test
    fun failedReplacementOfABackedUpTargetRestoresIt() {
        val source = local.file("/src/photo.jpg", sourceContent)
        val target = remote.file("/dst/photo.jpg", oldTargetContent)
        remote.moveReplacesExisting = false
        remote.onMove = { s, t ->
            if (".mftmp" in s && t == "/dst/photo.jpg") {
                throw IOException("rename failed")
            }
        }

        assertFails { source.copyTo(target, StandardCopyOption.REPLACE_EXISTING) }

        assertEquals(oldTargetContent, remote.content("/dst/photo.jpg"))
        assertEquals(emptyList<String>(), leftovers(remote))
        assertTrue(local.exists("/src/photo.jpg"))
    }
}
