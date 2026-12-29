/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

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
import java.io.InterruptedIOException
import java.util.UUID
import java8.nio.file.FileSystemException
import java8.nio.file.Files
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Replacing a document must keep the old one until the new one is complete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocumentReplaceTest {
    private lateinit var docs: Provider

    /** Unique IDs, so that no test sees the cached paths of another one. */
    private val prefix = UUID.randomUUID().toString()

    private lateinit var source: Path
    private lateinit var target: Path

    @Before
    fun setUp() {
        // The resolver needs the global application, which AppProvider sets at startup.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        val info = ProviderInfo().apply {
            authority = AUTHORITY
            exported = true
            grantUriPermissions = true
            readPermission = "android.permission.MANAGE_DOCUMENTS"
            writePermission = readPermission
        }
        docs = Robolectric.buildContentProvider(ResolverProxy::class.java).create(info).get()
            .documents
        docs.add(id("root"), "root", null, null)
        docs.add(id("from"), "from", id("root"), null)
        docs.add(id("to"), "to", id("root"), null)
        docs.add(id("new"), "a.txt", id("from"), "new")
        docs.add(id("old"), "a.txt", id("to"), "old")
        val root = DocumentsContract.buildTreeDocumentUri(AUTHORITY, id("root"))
            .createDocumentTreeRootPath()
        source = root.resolve("from").resolve("a.txt")
        target = root.resolve("to").resolve("a.txt")
    }

    @After
    fun tearDown() {
        Thread.interrupted()
    }

    @Test
    fun copyingReplacesTheFile() {
        copy()

        assertReplaced()
        assertSourceKept()
    }

    @Test
    fun movingReplacesTheFile() {
        move()

        assertReplaced()
        assertEquals(emptyList<Pair<String, String>>(), docs.list(id("from")))
    }

    @Test
    fun aFailedWriteKeepsTheOldFile() {
        docs.failure = Failure.WRITE

        assertThrows(FileSystemException::class.java) { copy() }

        assertKept()
    }

    @Test
    fun aFailedMoveKeepsTheOldFile() {
        docs.failure = Failure.MOVE

        assertThrows(FileSystemException::class.java) { move() }

        assertKept()
    }

    @Test
    fun aFailedRenameInTheSameFolderKeepsTheOldFile() {
        docs.add(id("other"), "b.txt", id("to"), "new")
        docs.failure = Failure.RENAME_OF_SOURCE
        docs.failingId = id("other")

        assertThrows(FileSystemException::class.java) {
            target.parent!!.resolve("b.txt").moveTo(target, StandardCopyOption.REPLACE_EXISTING)
        }

        assertEquals(listOf("a.txt" to "old", "b.txt" to "new"), docs.list(id("to")))
        assertEquals("old", read(target))
    }

    @Test
    fun aProviderThatChangesTheBackupNameStillReplaces() {
        docs.changesBackupName = true

        copy()

        assertReplaced()
    }

    @Test
    fun aProviderThatChangesTheBackupNameStillKeepsTheOldFile() {
        docs.changesBackupName = true
        docs.failure = Failure.WRITE

        assertThrows(FileSystemException::class.java) { copy() }

        assertKept()
    }

    @Test
    fun aFailedRestoreKeepsTheBackup() {
        docs.failure = Failure.WRITE
        docs.failsRestore = true

        val e = assertThrows(FileSystemException::class.java) { copy() }

        assertEquals(1, e.suppressed.size)
        val (name, content) = docs.list(id("to")).single()
        assertTrue(name, name.startsWith(".a.txt.mftmp"))
        assertEquals("old", content)
    }

    @Test
    fun aFailedRemovalOfTheBackupStillReplaces() {
        docs.failure = Failure.REMOVE_BACKUP

        copy()

        assertEquals("new", read(target))
        assertEquals(listOf("new", "old"), docs.list(id("to")).map { it.second }.sorted())
    }

    @Test
    fun anotherRenameFailureTouchesNothing() {
        docs.failure = Failure.RENAME

        assertThrows(FileSystemException::class.java) { copy() }
        assertThrows(FileSystemException::class.java) { move() }

        assertKept()
        assertEquals(emptyList<String>(), docs.calls)
    }

    @Test
    fun withoutTheRenameFlagTheFileIsReplacedAsBefore() {
        docs.flags = 0

        copy()

        assertReplaced()
        assertEquals("remove ${id("old")}", docs.calls.first())
    }

    @Test
    fun withUnsupportedRenameTheFileIsReplacedAsBefore() {
        docs.failure = Failure.RENAME_UNSUPPORTED

        copy()

        assertReplaced()
        assertEquals("remove ${id("old")}", docs.calls.first())
    }

    @Test
    fun anInterruptedCopyKeepsTheOldFile() {
        docs.failure = Failure.INTERRUPT

        assertThrows(InterruptedIOException::class.java) { copy() }
        Thread.interrupted()

        assertKept()
    }

    @Test
    fun aSlashInTheOldNameIsRestored() {
        docs.add(id("slash-new"), "b/c.txt", id("from"), "new")
        docs.add(id("slash-old"), "b/c.txt", id("to"), "old")
        docs.failure = Failure.WRITE

        assertThrows(FileSystemException::class.java) {
            source.parent!!.resolve("b\u2215c.txt").copyTo(
                target.parent!!.resolve("b\u2215c.txt"), StandardCopyOption.REPLACE_EXISTING
            )
        }

        assertEquals(listOf("a.txt" to "old", "b/c.txt" to "old"), docs.list(id("to")))
    }

    @Test
    fun aSourceThatCannotBeOpenedKeepsTheOldFileOnCopy() {
        assertOpenFailureKeepsTheOldFile(Failure.OPEN_SOURCE) { copy() }
    }

    @Test
    fun aSourceThatCannotBeOpenedKeepsTheOldFileOnMoveByCopy() {
        assertOpenFailureKeepsTheOldFile(Failure.OPEN_SOURCE) { move() }
    }

    @Test
    fun aTargetThatCannotBeOpenedKeepsTheOldFileOnCopy() {
        assertOpenFailureKeepsTheOldFile(Failure.OPEN_TARGET) { copy() }
    }

    @Test
    fun aTargetThatCannotBeOpenedKeepsTheOldFileOnMoveByCopy() {
        assertOpenFailureKeepsTheOldFile(Failure.OPEN_TARGET) { move() }
    }

    @Test
    fun aFolderIsNotMovedByCopying() {
        docs.add(id("folder"), "folder", id("from"), null)
        docs.add(id("inside"), "inside.txt", id("folder"), "inside")
        docs.supportsMove = false
        val folder = source.parent!!.resolve("folder")

        assertThrows(FileSystemException::class.java) {
            folder.moveTo(target.parent!!.resolve("folder"))
        }

        assertEquals(emptyList<String>(), docs.calls)
        assertTrue(Files.exists(folder))
        assertEquals(listOf("inside.txt" to "inside"), docs.list(id("folder")))
        assertEquals(listOf("a.txt" to "old"), docs.list(id("to")))
    }

    @Test
    fun aFileIsStillMovedByCopying() {
        docs.add(id("b"), "b.txt", id("from"), "b")
        docs.supportsMove = false

        source.parent!!.resolve("b.txt").moveTo(target.parent!!.resolve("b.txt"))

        assertEquals(listOf("a.txt" to "old", "b.txt" to "b"), docs.list(id("to")))
        assertEquals(listOf("a.txt" to "new"), docs.list(id("from")))
    }

    private fun assertOpenFailureKeepsTheOldFile(failure: Failure, transfer: () -> Unit) {
        docs.failure = failure
        docs.supportsMove = false

        assertThrows(NoSuchFileException::class.java) { transfer() }

        assertKept()
    }

    private fun id(name: String) = "$prefix-$name"

    private fun copy() {
        source.copyTo(target, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun move() {
        source.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun read(path: Path): String =
        path.newInputStream().use { it.readBytes().decodeToString() }

    private fun assertReplaced() {
        assertEquals(listOf("a.txt" to "new"), docs.list(id("to")))
        assertEquals("new", read(target))
    }

    private fun assertKept() {
        assertEquals(listOf("a.txt" to "old"), docs.list(id("to")))
        assertTrue(Files.exists(target))
        assertEquals("old", read(target))
        assertSourceKept()
    }

    private fun assertSourceKept() {
        assertEquals(listOf("a.txt" to "new"), docs.list(id("from")).filter { it.first == "a.txt" })
    }

    enum class Failure {
        WRITE, INTERRUPT, OPEN_SOURCE, OPEN_TARGET, MOVE, RENAME, RENAME_UNSUPPORTED,
        RENAME_OF_SOURCE, REMOVE_BACKUP
    }

    class Provider : DocumentsProvider() {
        private class Entry(var name: String, var parentId: String?, val file: File?)

        private val entries = linkedMapOf<String, Entry>()
        private var renames = 0

        var flags = Document.FLAG_SUPPORTS_RENAME
        var failure: Failure? = null
        var failingId: String? = null
        var failsRestore = false
        var changesBackupName = false
        var supportsMove = true

        /** The calls that change documents, except for renaming. */
        val calls = mutableListOf<String>()

        fun add(id: String, name: String, parentId: String?, content: String?) {
            val file = content?.let {
                File.createTempFile("document", null).apply { writeText(it) }
            }
            entries[id] = Entry(name, parentId, file)
        }

        fun list(parentId: String): List<Pair<String, String>> =
            entries.values.filter { it.parentId == parentId }
                .map { it.name to it.file!!.readText() }
                .sortedBy { it.first }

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
            addRow(arrayOf<Any?>(id, entry.name, mimeType, entry.file?.length() ?: 0L, flags))
        }

        override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
            generateSequence(entries[documentId]?.parentId) { entries[it]?.parentId }
                .any { it == parentDocumentId }

        override fun openDocument(
            documentId: String,
            mode: String,
            signal: CancellationSignal?
        ): ParcelFileDescriptor {
            val file = entries[documentId]?.file ?: throw FileNotFoundException(documentId)
            var parsedMode = ParcelFileDescriptor.parseMode(mode)
            if ('w' in mode) {
                when (failure) {
                    Failure.OPEN_TARGET -> throw FileNotFoundException("Cannot open target")
                    // Writing to it fails.
                    Failure.WRITE -> parsedMode = ParcelFileDescriptor.MODE_READ_ONLY
                    Failure.INTERRUPT -> Thread.currentThread().interrupt()
                    else -> {}
                }
            } else if (failure == Failure.OPEN_SOURCE && file.readText() == "new") {
                throw FileNotFoundException("Cannot open source")
            }
            return ParcelFileDescriptor.open(file, parsedMode)
        }

        override fun createDocument(
            parentDocumentId: String,
            mimeType: String,
            displayName: String
        ): String {
            val id = "$parentDocumentId/$displayName"
            add(id, displayName, parentDocumentId, "")
            calls += "create $id"
            return id
        }

        /** Changes the ID, like a provider whose IDs are paths. */
        override fun renameDocument(documentId: String, displayName: String): String {
            val entry = entries[documentId] ?: throw FileNotFoundException(documentId)
            val isBackup = ".mftmp" in displayName
            if (failure == Failure.RENAME_UNSUPPORTED) {
                throw UnsupportedOperationException()
            }
            check(failure != Failure.RENAME) { "Cannot rename" }
            check(failure != Failure.RENAME_OF_SOURCE || documentId != failingId) {
                "Cannot rename"
            }
            check(!failsRestore || isBackup) { "Cannot restore" }
            entry.name = if (isBackup && changesBackupName) "changed$displayName" else displayName
            val newId = "$documentId~${++renames}"
            entries.remove(documentId)
            entries[newId] = entry
            return newId
        }

        override fun moveDocument(
            sourceDocumentId: String,
            sourceParentDocumentId: String,
            targetParentDocumentId: String
        ): String {
            if (!supportsMove) {
                throw UnsupportedOperationException()
            }
            check(failure != Failure.MOVE) { "Cannot move" }
            calls += "move $sourceDocumentId"
            entries.getValue(sourceDocumentId).parentId = targetParentDocumentId
            return sourceDocumentId
        }

        override fun removeDocument(documentId: String, parentDocumentId: String) {
            deleteDocument(documentId)
        }

        override fun deleteDocument(documentId: String) {
            val entry = entries[documentId] ?: throw FileNotFoundException(documentId)
            check(failure != Failure.REMOVE_BACKUP || ".mftmp" !in entry.name) { "Cannot remove" }
            calls += "remove $documentId"
            entries.remove(documentId)
        }
    }

    /** Robolectric calls the old query(), which DocumentsProvider does not accept. */
    class ResolverProxy : ContentProvider() {
        val documents = Provider()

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
        const val AUTHORITY = "test.documents"

        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS
        )
    }
}
