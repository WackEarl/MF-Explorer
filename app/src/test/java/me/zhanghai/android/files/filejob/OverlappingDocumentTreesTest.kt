/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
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
import java.util.UUID
import java8.nio.file.FileSystemException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.BackgroundActivityStarter
import me.zhanghai.android.files.provider.common.toCopyOptions
import me.zhanghai.android.files.provider.document.DocumentCopyMove
import me.zhanghai.android.files.provider.document.DocumentPath
import me.zhanghai.android.files.provider.document.createDocumentTreeRootPath
import me.zhanghai.android.files.util.getArgs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Two added trees of one document source can overlap, so that two different paths name the same
 * document. Replacing or moving must then not remove the source.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [OverlappingDocumentTreesTest.DialogShadow::class])
class OverlappingDocumentTreesTest {
    private lateinit var harness: FileJobTestHarness
    private lateinit var docs: TreeProvider

    /** Unique IDs, so that no test sees the cached paths of another one. */
    private val prefix = UUID.randomUUID().toString()

    /** The first tree, containing the folder `d`. */
    private lateinit var tree1: Path

    /** The second tree, which is the folder `d` itself. */
    private lateinit var tree2: Path

    @Before
    fun setUp() {
        DialogShadow.reset()
        harness = FileJobTestHarness()
        docs = createProvider()
        docs.directory(id("root"), "root", null)
        docs.directory(id("d"), "d", id("root"))
        docs.file(id("a"), "a.txt", id("d"), "a")
        docs.directory(id("sub"), "sub", id("d"))
        docs.file(id("b"), "b.txt", id("sub"), "b")
        tree1 = tree(id("root"))
        tree2 = tree(id("d"))
    }

    @After
    fun tearDown() {
        DialogShadow.reset()
    }

    @Test
    fun copyingAFileOverItselfKeepsIt() {
        copy(tree1.resolve("d").resolve("a.txt"), tree2)

        assertOverItself(R.string.file_job_cannot_copy_over_itself_title)
    }

    @Test
    fun movingAFileOverItselfKeepsIt() {
        move(tree1.resolve("d").resolve("a.txt"), tree2)

        assertOverItself(R.string.file_job_cannot_move_over_itself_title)
    }

    @Test
    fun movingAFolderOverItselfKeepsIt() {
        move(tree1.resolve("d").resolve("sub"), tree2)

        assertOverItself(R.string.file_job_cannot_move_over_itself_title)
    }

    @Test
    fun copyingAFolderIntoItselfDoesNothing() {
        copy(tree1.resolve("d"), tree2)

        assertOverItself(R.string.file_job_cannot_copy_into_itself_title)
    }

    @Test
    fun movingAFolderIntoItselfDoesNothing() {
        move(tree1.resolve("d"), tree2)

        assertOverItself(R.string.file_job_cannot_move_into_itself_title)
    }

    @Test
    fun anotherFileOfTheSameNameIsReplaced() {
        docs.file("other", "a.txt", id("root"), "other")

        copy(tree1.resolve("a.txt"), tree2)

        assertEquals(emptyList<String>(), DialogShadow.errorTitles)
        assertEquals(1, DialogShadow.conflicts)
        assertEquals(listOf("other"), docs.contents(id("d"), "a.txt"))
        assertEquals(listOf(id("a")), docs.removed)
    }

    @Test
    fun aNewFileIsCopiedWithoutDialog() {
        docs.file("new", "new.txt", id("root"), "new")

        copy(tree1.resolve("new.txt"), tree2)

        assertEquals(emptyList<String>(), DialogShadow.errorTitles)
        assertEquals(0, DialogShadow.conflicts)
        assertEquals(listOf("new"), docs.contents(id("d"), "new.txt"))
        assertEquals(emptyList<String>(), docs.removed)
    }

    @Test
    fun replacingAFileWithItselfByCopyFails() {
        assertThrows(FileSystemException::class.java) {
            DocumentCopyMove.copy(
                tree1.resolve("d").resolve("a.txt") as DocumentPath,
                tree2.resolve("a.txt") as DocumentPath, replaceExisting()
            )
        }

        assertUntouched()
    }

    @Test
    fun replacingAFileWithItselfByMoveFails() {
        assertThrows(FileSystemException::class.java) {
            DocumentCopyMove.move(
                tree1.resolve("d").resolve("a.txt") as DocumentPath,
                tree2.resolve("a.txt") as DocumentPath, replaceExisting()
            )
        }

        assertUntouched()
    }

    private fun id(name: String) = "$prefix-$name"

    private fun replaceExisting() = arrayOf(StandardCopyOption.REPLACE_EXISTING).toCopyOptions()

    private fun assertOverItself(title: Int) {
        val expected = RuntimeEnvironment.getApplication().getString(title)
        assertEquals(listOf(expected), DialogShadow.errorTitles)
        assertEquals(0, DialogShadow.conflicts)
        assertUntouched()
    }

    private fun assertUntouched() {
        assertEquals(listOf("a"), docs.contents(id("d"), "a.txt"))
        assertEquals(listOf("b"), docs.contents(id("sub"), "b.txt"))
        assertEquals(emptyList<String>(), docs.removed)
        assertEquals(emptyList<String>(), docs.moved)
        assertEquals(emptyList<String>(), docs.created)
    }

    private fun copy(source: Path, targetDirectory: Path) {
        harness.run(CopyFileJob(listOf(source), targetDirectory))
    }

    private fun move(source: Path, targetDirectory: Path) {
        harness.run(MoveFileJob(listOf(source), targetDirectory))
    }

    private fun tree(rootId: String): Path =
        DocumentsContract.buildTreeDocumentUri(AUTHORITY, rootId).createDocumentTreeRootPath()

    private fun createProvider(): TreeProvider {
        val info = ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }
        return Robolectric.buildContentProvider(ResolverProxy::class.java).create(info).get()
            .documents
    }

    class TreeProvider : DocumentsProvider() {
        private class Entry(val name: String, var parentId: String?, val file: File?)

        private val entries = linkedMapOf<String, Entry>()

        val removed = mutableListOf<String>()
        val moved = mutableListOf<String>()
        val created = mutableListOf<String>()

        fun directory(id: String, name: String, parentId: String?) {
            entries[id] = Entry(name, parentId, null)
        }

        fun file(id: String, name: String, parentId: String, content: String) {
            val file = File.createTempFile("document", null).apply { writeText(content) }
            entries[id] = Entry(name, parentId, file)
        }

        fun contents(parentId: String, name: String): List<String> =
            entries.values.filter { it.parentId == parentId && it.name == name }
                .map { it.file!!.readText() }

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
                entries.filter { it.value.parentId == parentDocumentId }
                    .forEach { addEntry(it.key) }
            }

        private fun MatrixCursor.addEntry(id: String) {
            val entry = entries[id] ?: throw FileNotFoundException(id)
            val mimeType = if (entry.file == null) Document.MIME_TYPE_DIR else "text/plain"
            addRow(arrayOf<Any?>(id, entry.name, mimeType, entry.file?.length() ?: 0L, 0))
        }

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
            ancestors(documentId).any { it == parentDocumentId }

        private fun ancestors(documentId: String): Sequence<String> =
            generateSequence(entries[documentId]?.parentId) { entries[it]?.parentId }

        override fun openDocument(
            documentId: String,
            mode: String,
            signal: CancellationSignal?
        ): ParcelFileDescriptor =
            ParcelFileDescriptor.open(
                entries[documentId]?.file ?: throw FileNotFoundException(documentId),
                ParcelFileDescriptor.parseMode(mode)
            )

        override fun createDocument(
            parentDocumentId: String,
            mimeType: String,
            displayName: String
        ): String {
            // Stops a folder that is copied into itself, which would otherwise never end.
            check(ancestors(parentDocumentId).count() < MAX_DEPTH) { "too deep" }
            val id = "$parentDocumentId/$displayName"
            if (mimeType == Document.MIME_TYPE_DIR) {
                directory(id, displayName, parentDocumentId)
            } else {
                file(id, displayName, parentDocumentId, "")
            }
            created += id
            return id
        }

        override fun moveDocument(
            sourceDocumentId: String,
            sourceParentDocumentId: String,
            targetParentDocumentId: String
        ): String {
            moved += sourceDocumentId
            // Like a real file system, which would otherwise lose the folder.
            check(
                targetParentDocumentId != sourceDocumentId
                    && !isChildDocument(sourceDocumentId, targetParentDocumentId)
            ) { "into itself" }
            entries.getValue(sourceDocumentId).parentId = targetParentDocumentId
            return sourceDocumentId
        }

        override fun removeDocument(documentId: String, parentDocumentId: String) {
            deleteDocument(documentId)
        }

        override fun deleteDocument(documentId: String) {
            removed += documentId
            entries.filter { it.value.parentId == documentId }.keys.toList()
                .forEach { deleteDocument(it) }
            entries.remove(documentId) ?: throw FileNotFoundException(documentId)
        }
    }

    /** Robolectric calls the old query(), which DocumentsProvider does not accept. */
    class ResolverProxy : ContentProvider() {
        val documents = TreeProvider()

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

    /** Skips every error dialog and replaces on every conflict, recording which were shown. */
    @Implements(BackgroundActivityStarter::class)
    class DialogShadow {
        @Implementation
        fun startActivity(
            intent: Intent,
            title: CharSequence,
            text: CharSequence?,
            context: Context
        ) {
            if (intent.component?.className == FileJobConflictDialogActivity::class.java.name) {
                conflicts++
                intent.extras!!.getArgs<FileJobConflictDialogFragment.Args>()
                    .listener(FileJobConflictAction.MERGE_OR_REPLACE, null, false)
                return
            }
            val args = intent.extras!!.getArgs<FileJobErrorDialogFragment.Args>()
            errorTitles += args.title.toString()
            // "Skip" is the first button, except on the error dialog, where that one is "Retry".
            val skip = if (args.neutralButtonText == null) {
                FileJobErrorAction.POSITIVE
            } else {
                FileJobErrorAction.NEGATIVE
            }
            args.listener(skip, false)
        }

        companion object {
            val errorTitles = mutableListOf<String>()
            var conflicts = 0

            fun reset() {
                errorTitles.clear()
                conflicts = 0
            }
        }
    }

    private companion object {
        const val AUTHORITY = "test.documents"
        const val MAX_DEPTH = 8

        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS
        )
    }
}
