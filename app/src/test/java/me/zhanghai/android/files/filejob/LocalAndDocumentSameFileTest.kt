/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.pm.ProviderInfo
import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import java.io.File
import java.util.UUID
import java8.nio.file.FileSystemException
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.provider.common.ProviderHooks
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.resetProviderHooks
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.provider.root.RootStrategy
import me.zhanghai.android.files.util.getArgs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder

/**
 * A folder of the storage provider and a local path can name the same place. Copying or moving
 * between them must not remove the source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class LocalAndDocumentSameFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var harness: FileJobTestHarness
    private lateinit var docs: OverlappingDocumentTreesTest.TreeProvider

    /** Unique IDs, so that no test sees the cached paths of another one. */
    private val name = UUID.randomUUID().toString()

    /** The added folder, as a document tree and as a local directory. */
    private lateinit var tree: Path
    private lateinit var local: Path

    private val errorTitles = mutableListOf<String>()

    @Before
    fun setUp() {
        ShadowBackgroundActivityStarter.reset()
        ShadowBackgroundActivityStarter.errorReply = { args ->
            errorTitles += args.title.toString()
            // "Skip" is the first button, except on the error dialog, where that one is "Retry".
            if (args.neutralButtonText == null) {
                FileJobErrorAction.POSITIVE
            } else {
                FileJobErrorAction.NEGATIVE
            }
        }
        harness = FileJobTestHarness()
        val primary = folder.newFolder("primary").canonicalFile
        val volume = StorageVolumeBuilder(
            "primary", primary, "primary", Process.myUserHandle(), Environment.MEDIA_MOUNTED
        ).setIsPrimary(true).build()
        ProviderHooks.storageVolumes = { listOf(volume) }
        ProviderHooks.rootStrategy = { RootStrategy.NEVER }
        docs = createProvider()
        docs.directory(id(""), name, null)
        docs.file(id("/a.txt"), "a.txt", id(""), "a")
        docs.directory(id("/sub"), "sub", id(""))
        docs.file(id("/sub/b.txt"), "b.txt", id("/sub"), "b")
        tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, id(""))
            .createDocumentTreeRootPath()
        val directory = File(primary, name)
        File(directory, "sub").mkdirs()
        File(directory, "a.txt").writeText("a")
        local = Paths.get(directory.path)
    }

    @After
    fun tearDown() {
        ShadowBackgroundActivityStarter.reset()
        resetProviderHooks()
    }

    @Test
    fun copyingAFileOverItselfKeepsIt() {
        harness.run(CopyFileJob(listOf(tree.resolve("a.txt")), local))

        assertDialog(R.string.file_job_cannot_copy_over_itself_title)
    }

    @Test
    fun movingAFileOverItselfKeepsIt() {
        harness.run(MoveFileJob(listOf(tree.resolve("a.txt")), local))

        assertDialog(R.string.file_job_cannot_move_over_itself_title)
    }

    @Test
    fun copyingAFolderIntoItselfDoesNothing() {
        harness.run(CopyFileJob(listOf(tree.resolve("sub")), local.resolve("sub")))

        assertDialog(R.string.file_job_cannot_copy_into_itself_title)
    }

    @Test
    fun movingAFolderIntoItselfDoesNothing() {
        harness.run(MoveFileJob(listOf(tree.resolve("sub")), local.resolve("sub")))

        assertDialog(R.string.file_job_cannot_move_into_itself_title)
    }

    @Test
    fun replacingADocumentWithItsLocalPathFails() {
        val source = tree.resolve("a.txt")
        val target = local.resolve("a.txt")

        assertSameFileFailure { source.copyTo(target, StandardCopyOption.REPLACE_EXISTING) }
        assertSameFileFailure { source.moveTo(target, StandardCopyOption.REPLACE_EXISTING) }
    }

    @Test
    fun replacingALocalPathWithItsDocumentFails() {
        val source = local.resolve("a.txt")
        val target = tree.resolve("a.txt")

        assertSameFileFailure { source.copyTo(target, StandardCopyOption.REPLACE_EXISTING) }
        assertSameFileFailure { source.moveTo(target, StandardCopyOption.REPLACE_EXISTING) }
    }

    private fun id(path: String) = "primary:$name$path"

    private fun assertSameFileFailure(block: () -> Unit) {
        val exception = assertThrows(FileSystemException::class.java) { block() }

        assertEquals("Source and target are the same file", exception.reason)
        assertUntouched()
    }

    private fun assertDialog(title: Int) {
        val expected = RuntimeEnvironment.getApplication().getString(title)
        assertEquals(listOf(expected), errorTitles)
        assertUntouched()
    }

    private fun assertUntouched() {
        assertEquals(listOf("a"), docs.contents(id(""), "a.txt"))
        assertEquals(listOf("b"), docs.contents(id("/sub"), "b.txt"))
        assertEquals(emptyList<String>(), docs.removed)
        assertEquals(emptyList<String>(), docs.moved)
        assertEquals(emptyList<String>(), docs.created)
    }

    private fun createProvider(): OverlappingDocumentTreesTest.TreeProvider {
        val info = ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }
        return Robolectric
            .buildContentProvider(OverlappingDocumentTreesTest.ResolverProxy::class.java)
            .create(info).get().documents
    }

    private companion object {
        const val AUTHORITY = DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY
    }
}
