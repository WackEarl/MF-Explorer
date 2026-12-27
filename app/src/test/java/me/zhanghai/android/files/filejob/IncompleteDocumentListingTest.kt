/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java8.nio.file.Files
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * A move may only delete a folder of a document source when its listing was complete: deleting a
 * document directory also deletes what the listing did not name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IncompleteDocumentListingTest {
    private lateinit var harness: FileJobTestHarness
    private lateinit var target: TestFileSystem

    @Before
    fun setUp() {
        harness = FileJobTestHarness()
        target = harness.newFileSystem()
        target.directory("/t")
    }

    @Test
    fun emptyListingWithErrorKeepsFolderAndReportsTheError() {
        val docs = source("empty-error")
        docs.directory("d", "folder", docs.rootId)
        docs.file("a", "a.txt", "d")
        docs.errors["d"] = ERROR
        docs.unlisted += "a"

        move(docs.root.resolve("folder"))

        assertTrue(docs.keeps("d", "a"))
        val toast = ShadowToast.getTextOfLatestToast()
        assertTrue(toast, toast != null && ERROR in toast)
    }

    @Test
    fun partialListingWithErrorMovesListedFilesAndKeepsTheRest() {
        val docs = source("partial-error")
        docs.directory("d", "folder", docs.rootId)
        docs.file("a", "a.txt", "d")
        docs.file("b", "b.txt", "d")
        docs.errors["d"] = ERROR
        docs.unlisted += "b"

        move(docs.root.resolve("folder"))

        assertEquals("a", target.content("/t/folder/a.txt"))
        assertFalse(docs.keeps("a"))
        assertTrue(docs.keeps("d", "b"))
    }

    @Test
    fun completeListingMovesFolder() {
        val docs = source("complete")
        docs.directory("d", "folder", docs.rootId)
        docs.file("a", "a.txt", "d")

        move(docs.root.resolve("folder"))

        assertEquals("a", target.content("/t/folder/a.txt"))
        assertFalse(docs.keeps("d"))
        assertFalse(docs.keeps("a"))
    }

    @Test
    fun emptyFolderWithoutErrorMoves() {
        val docs = source("empty")
        docs.directory("d", "folder", docs.rootId)

        move(docs.root.resolve("folder"))

        assertTrue(target.exists("/t/folder"))
        assertFalse(docs.keeps("d"))
    }

    @Test
    fun unlistedNameInListingWithErrorIsNotReportedAsMissing() {
        val docs = source("lookup")
        docs.file("a", "a.txt", docs.rootId)
        docs.errors[docs.rootId] = ERROR
        docs.unlisted += "a"

        val exception = assertThrows(IOException::class.java) {
            Files.newInputStream(docs.root.resolve("a.txt")).close()
        }

        assertFalse(exception.toString(), exception is NoSuchFileException)
        assertTrue(exception.toString(), ERROR in exception.toString())
    }

    @Test
    fun androidDirectoryOnPrimaryStorageKeepsHiddenAppData() {
        val docs = systemSource("primary:")
        docs.directory("primary:Android", "Android", "primary:")
        docs.directory("primary:Android/data", "data", "primary:Android")
        docs.directory("primary:Android/obb", "obb", "primary:Android")
        docs.file("primary:Android/data/a", "a.txt", "primary:Android/data")
        docs.unlisted += listOf(
            "primary:Android/data", "primary:Android/obb", "primary:Android/data/a"
        )

        move(docs.root.resolve("Android"))

        assertTrue(
            docs.keeps("primary:Android", "primary:Android/data", "primary:Android/data/a")
        )
    }

    @Test
    fun androidDirectoryOnSdCardKeepsHiddenAppData() {
        val docs = systemSource("1234-5678:")
        docs.directory("1234-5678:Android", "Android", "1234-5678:")
        docs.directory("1234-5678:Android/data", "data", "1234-5678:Android")
        docs.file("1234-5678:Android/data/a", "a.txt", "1234-5678:Android/data")
        docs.unlisted += "1234-5678:Android/data"

        move(docs.root.resolve("Android"))

        assertTrue(docs.keeps("1234-5678:Android", "1234-5678:Android/data/a"))
    }

    @Test
    fun ordinaryFolderOfSystemProviderMoves() {
        val docs = systemSource("primary:")
        docs.directory("primary:Download", "Download", "primary:")
        docs.directory("primary:Download/x", "x", "primary:Download")
        docs.file("primary:Download/x/a", "a.txt", "primary:Download/x")

        move(docs.root.resolve("Download").resolve("x"))

        assertEquals("primary:Download/x/a", target.content("/t/x/a.txt"))
        assertFalse(docs.keeps("primary:Download/x"))
    }

    private fun move(source: Path) {
        harness.run(MoveFileJob(listOf(source), target.path("/t")))
    }

    /** A source of another app, with its own tree root so that no test sees cached paths. */
    private fun source(rootId: String): ListingProvider = createProvider("test.documents", rootId)

    private fun systemSource(rootId: String): ListingProvider =
        createProvider(DocumentsContractCompat.EXTERNAL_STORAGE_PROVIDER_AUTHORITY, rootId)

    private fun createProvider(authority: String, rootId: String): ListingProvider {
        val info = ProviderInfo().apply {
            this.authority = authority
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }
        val provider = Robolectric.buildContentProvider(ResolverProxy::class.java).create(info)
            .get().documents
        provider.rootId = rootId
        provider.root = DocumentsContract.buildTreeDocumentUri(authority, rootId)
            .createDocumentTreeRootPath()
        provider.directory(rootId, "root", null)
        return provider
    }

    class ListingProvider : DocumentsProvider() {
        private class Entry(val name: String, val parentId: String?, val file: File?)

        private val entries = linkedMapOf<String, Entry>()

        /** Directory IDs whose listing carries this `EXTRA_ERROR`. */
        val errors = mutableMapOf<String, String>()

        /** Documents that exist but that no listing names. */
        val unlisted = mutableSetOf<String>()

        lateinit var rootId: String
        lateinit var root: Path

        fun directory(id: String, name: String, parentId: String?) {
            entries[id] = Entry(name, parentId, null)
        }

        /** The content of the file is its [id]. */
        fun file(id: String, name: String, parentId: String) {
            val file = File.createTempFile("document", null).apply { writeText(id) }
            entries[id] = Entry(name, parentId, file)
        }

        fun keeps(vararg ids: String): Boolean = ids.all { it in entries }

        override fun onCreate(): Boolean = true

        override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(COLUMNS)

        override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor =
            MatrixCursor(COLUMNS).apply { addEntry(documentId) }

        override fun queryChildDocuments(
            parentDocumentId: String,
            projection: Array<out String>?,
            sortOrder: String?
        ): Cursor =
            MatrixCursor(COLUMNS).apply {
                errors[parentDocumentId]?.let {
                    extras = Bundle().apply { putString(DocumentsContract.EXTRA_ERROR, it) }
                }
                entries.filter { it.value.parentId == parentDocumentId && it.key !in unlisted }
                    .forEach { addEntry(it.key) }
            }

        private fun MatrixCursor.addEntry(id: String) {
            val entry = entries[id] ?: throw FileNotFoundException(id)
            val mimeType = if (entry.file == null) Document.MIME_TYPE_DIR else "text/plain"
            addRow(arrayOf<Any?>(id, entry.name, mimeType, entry.file?.length() ?: 0L, 0))
        }

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = true

        override fun openDocument(
            documentId: String,
            mode: String,
            signal: CancellationSignal?
        ): ParcelFileDescriptor =
            ParcelFileDescriptor.open(
                entries[documentId]?.file ?: throw FileNotFoundException(documentId),
                ParcelFileDescriptor.parseMode(mode)
            )

        /** Deletes recursively, including what no listing names. */
        override fun deleteDocument(documentId: String) {
            entries.filter { it.value.parentId == documentId }.keys.toList()
                .forEach { deleteDocument(it) }
            entries.remove(documentId) ?: throw FileNotFoundException(documentId)
        }
    }

    /** Robolectric calls the old query(), which DocumentsProvider does not accept. */
    class ResolverProxy : ContentProvider() {
        val documents = ListingProvider()

        override fun attachInfo(context: Context, info: ProviderInfo) {
            super.attachInfo(context, info)
            documents.attachInfo(context, info)
        }

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = documents.query(uri, projection, null as Bundle?, null)

        override fun getType(uri: Uri): String? = documents.getType(uri)

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
            0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
            documents.call(method, arg, extras)

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
            documents.openFile(uri, mode)
    }

    private companion object {
        const val ERROR = "source is offline"

        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS
        )
    }
}
