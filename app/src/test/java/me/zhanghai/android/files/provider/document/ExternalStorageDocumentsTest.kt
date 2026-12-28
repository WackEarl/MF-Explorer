/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import android.os.Environment
import android.os.Process
import android.provider.DocumentsContract
import java.io.File
import java.nio.file.Files
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.filejob.FileJobTestHarness
import me.zhanghai.android.files.provider.common.ProviderHooks
import me.zhanghai.android.files.provider.common.resetProviderHooks
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalStorageDocumentsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var primary: File
    private lateinit var card: File

    @Before
    fun setUp() {
        // Installs the file system providers.
        FileJobTestHarness()
        primary = folder.newFolder("primary").canonicalFile
        card = folder.newFolder("card").canonicalFile
        val volumes = listOf(
            volume("primary", primary, isPrimary = true, uuid = null),
            volume("card", card, isPrimary = false, uuid = "1234-ABCD")
        )
        ProviderHooks.storageVolumes = { volumes }
    }

    @After
    fun tearDown() {
        resetProviderHooks()
    }

    @Test
    fun aTreeBelowThePrimaryVolume() {
        assertSame(document("primary:G", "a.txt"), local(primary, "G/a.txt"))
    }

    @Test
    fun theTreeOfThePrimaryVolume() {
        assertSame(document("primary:", "G/a.txt"), local(primary, "G/a.txt"))
        assertSame(document("primary:"), local(primary, ""))
    }

    @Test
    fun theHomeTreeIsTheDocumentsFolder() {
        assertSame(document("home:", "a.txt"), local(primary, "Documents/a.txt"))
    }

    @Test
    fun aTreeOfAnotherVolume() {
        assertSame(document("1234-ABCD:G", "a.txt"), local(card, "G/a.txt"))
        assertSame(document("1234-abcd:G", "a.txt"), local(card, "G/a.txt"))
    }

    @Test
    fun aLocalPathThroughASymbolicLink() {
        val link = File(folder.root, "sdcard")
        Files.createSymbolicLink(link.toPath(), primary.toPath())
        primary.resolve("G").mkdirs()
        primary.resolve("G/a.txt").writeText("a")

        assertSame(document("primary:G", "a.txt"), local(link, "G/a.txt"))
    }

    @Test
    fun caseIsIgnored() {
        assertSame(document("primary:G", "a.txt"), local(primary, "g/A.TXT"))
    }

    @Test
    fun otherPlacesDiffer() {
        val local = local(primary, "G/a.txt")
        assertDifferent(document("primary:G", "b.txt"), local)
        assertDifferent(document("primary:H", "a.txt"), local)
        assertDifferent(document("5678-EF01:G", "a.txt"), local)
        assertDifferent(document("primary:G", "a.txt", authority = "test.documents"), local)
    }

    @Test
    fun aPathLiesInAFolderComponentByComponent() {
        assertTrue(isInLocation(document("primary:G", "a"), local(primary, "G/a/b")))
        assertTrue(isInLocation(local(primary, "G/a"), document("primary:G", "a/b")))
        assertFalse(isInLocation(document("primary:G", "a"), local(primary, "G/ab")))
        assertFalse(isInLocation(local(primary, "G/a"), document("primary:G", "ab")))
    }

    @Test
    fun twoPathsOfOneKindAreNotCompared() {
        val local = local(primary, "G/a.txt")
        val document = document("primary:G", "a.txt")
        assertDifferent(local, local)
        assertDifferent(document, document)
    }

    private fun assertSame(document: Path, local: Path) {
        assertTrue(isSameLocation(document, local))
        assertTrue(isSameLocation(local, document))
        assertTrue(isInLocation(document, local))
        assertTrue(isInLocation(local, document))
    }

    private fun assertDifferent(path: Path, path2: Path) {
        assertFalse(isSameLocation(path, path2))
        assertFalse(isSameLocation(path2, path))
        assertFalse(isInLocation(path, path2))
        assertFalse(isInLocation(path2, path))
    }

    private fun local(directory: File, relative: String): Path =
        Paths.get(File(directory, relative).path)

    private fun document(
        treeId: String,
        relative: String = "",
        authority: String = DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY
    ): Path {
        val root = DocumentsContract.buildTreeDocumentUri(authority, treeId)
            .createDocumentTreeRootPath()
        return if (relative.isEmpty()) root else root.resolve(relative)
    }

    private fun volume(id: String, directory: File, isPrimary: Boolean, uuid: String?) =
        StorageVolumeBuilder(
            id, directory, id, Process.myUserHandle(), Environment.MEDIA_MOUNTED
        ).setIsPrimary(isPrimary).apply { if (uuid != null) setFsUuid(uuid) }.build()
}
