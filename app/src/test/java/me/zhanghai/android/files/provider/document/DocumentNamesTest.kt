/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.document

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import me.zhanghai.android.files.provider.common.OmittedEntries
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.content.resolver.ResolverException
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/** Display names of documents are free text, so they are not always usable as a path name. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DocumentNamesTest {
    /** Returns [names] as the children of every document, with the ID "id:" and the name. */
    private class FakeDocuments(var names: List<String>) : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cursor = MatrixCursor(
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                )
            )
            names.forEach { cursor.addRow(arrayOf("id:$it", it)) }
            return cursor
        }

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            args: Array<out String>?
        ): Int = 0
    }

    private val documents = FakeDocuments(emptyList())
    private val root by lazy {
        DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
            .createDocumentTreeRootPath() as DocumentPath
    }

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        ShadowContentResolver.registerProviderInternal(AUTHORITY, documents)
    }

    private fun child(name: String): DocumentPath = root.resolve(name.toByteString())

    private fun documentId(path: DocumentPath): String =
        DocumentsContract.getDocumentId(DocumentResolver.getDocumentUri(path))

    @Test
    fun aSlashInADisplayNameIsPartOfTheName() {
        documents.names = listOf("one.txt", "Invoice 1/2.pdf")

        val paths = DocumentResolver.queryChildren(root)

        assertEquals(listOf(child("one.txt"), child("Invoice 1\u22152.pdf")), paths)
        assertEquals("id:Invoice 1/2.pdf", documentId(paths[1] as DocumentPath))
        assertFalse(root in OmittedEntries)
    }

    @Test
    fun aDocumentWithASlashIsFoundWithoutAListing() {
        documents.names = listOf("one.txt", "Offer 3/4.pdf")

        assertEquals("id:Offer 3/4.pdf", documentId(child("Offer 3\u22154.pdf")))
    }

    @Test
    fun unusableDisplayNamesAreLeftOut() {
        documents.names = listOf("", ".", "..", "a\u0000b", "two.txt")

        assertEquals(listOf(child("two.txt")), DocumentResolver.queryChildren(root))
        assertTrue(root in OmittedEntries)

        documents.names = listOf("two.txt")
        DocumentResolver.queryChildren(root)
        assertFalse(root in OmittedEntries)
    }

    @Test
    fun unusableDisplayNamesDoNotStopTheSearchForADocument() {
        documents.names = listOf("", ".", "..", "a\u0000b", "three.txt")

        assertEquals("id:three.txt", documentId(child("three.txt")))
        assertThrows(ResolverException::class.java) { documentId(child("four.txt")) }
    }

    private companion object {
        const val AUTHORITY = "com.example.documents"
    }
}
