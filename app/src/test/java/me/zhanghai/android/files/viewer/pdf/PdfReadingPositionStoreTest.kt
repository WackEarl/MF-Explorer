/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.app.Application
import android.content.Context
import android.net.Uri
import me.zhanghai.android.files.settings.PathSettingsKeys
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PdfReadingPositionStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var store: PdfReadingPositionStore

    private fun position(page: Int = 3, pageCount: Int = 12) =
        PdfReadingPosition(pageCount, page, 120.5f, 340.25f, 1.75f)

    private fun prefs() =
        context.getSharedPreferences(PdfReadingPositionStore.PREFS_NAME, Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        PdfReadingPositionStore.resetInstanceForTesting()
        store = PdfReadingPositionStore.getInstance(context)
        store.clear()
    }

    @After
    fun tearDown() {
        store.clear()
    }

    @Test
    fun savedPositionIsReadBack() {
        store.save("k", position())

        assertEquals(position(), store.get("k"))
        assertNull(store.get("other"))
    }

    @Test
    fun savingAgainReplacesThePosition() {
        store.save("k", position(page = 3))
        store.save("k", position(page = 7))

        assertEquals(7, store.get("k")!!.page)
        assertEquals(1, prefs().all.size)
    }

    @Test
    fun removeDeletesTheEntryFromMemoryAndFromTheFile() {
        store.save("k", position())

        store.remove("k")

        assertNull(store.get("k"))
        assertTrue(prefs().all.isEmpty())
    }

    @Test
    fun lruEvictsLeastRecentlyUsedEntries() {
        val limited = PdfReadingPositionStore(
            context.getSharedPreferences("pdf_reading_positions_lru_test", Context.MODE_PRIVATE),
            maxEntries = 3
        )
        limited.clear()
        limited.save("a", position(1))
        limited.save("b", position(2))
        limited.save("c", position(3))
        // Reading a makes b the least recently used one.
        assertNotNull(limited.get("a"))
        limited.save("d", position(4))

        assertNull(limited.get("b"))
        assertNotNull(limited.get("a"))
        assertNotNull(limited.get("c"))
        assertNotNull(limited.get("d"))
        limited.clear()
    }

    @Test
    fun defaultLimitCapsAtTwoHundredEntries() {
        assertEquals(200, PdfReadingPositionStore.DEFAULT_MAX_ENTRIES)
        for (i in 0 until 205) {
            store.save("key$i", position())
        }

        assertEquals(200, prefs().all.size)
        assertNull(store.get("key0"))
        assertNotNull(store.get("key204"))
    }

    @Test
    fun malformedEntriesAreIgnoredAndRemovedOnLoad() {
        store.clear()
        val good = "v1:5:12:3:1.0:2.0:1.5"
        prefs().edit()
            .putString("good", good)
            .putString("garbage", "hello")
            .putString("oldVersion", "v0:5:12:3:1.0:2.0:1.5")
            .putString("tooShort", "v1:5:12:3:1.0:2.0")
            .putString("pageOutOfRange", "v1:5:12:12:1.0:2.0:1.5")
            .putString("negativePage", "v1:5:12:-1:1.0:2.0:1.5")
            .putString("nan", "v1:5:12:3:NaN:2.0:1.5")
            .putString("zeroZoom", "v1:5:12:3:1.0:2.0:0.0")
            .putString("noPages", "v1:5:0:0:1.0:2.0:1.5")
            .putInt("notAString", 4)
            .commit()
        PdfReadingPositionStore.resetInstanceForTesting()

        val fresh = PdfReadingPositionStore.getInstance(context)
        fresh.preload()

        assertEquals(PdfReadingPosition(12, 3, 1.0f, 2.0f, 1.5f), fresh.get("good"))
        assertEquals(setOf("good"), prefs().all.keys)
    }

    @Test
    fun aNewInstanceAfterProcessDeathReadsThePersistedPositions() {
        store.save("k", position())
        PdfReadingPositionStore.resetInstanceForTesting()

        assertEquals(position(), PdfReadingPositionStore.getInstance(context).get("k"))
    }

    @Test
    fun getInstanceIsASingleton() {
        assertSame(store, PdfReadingPositionStore.getInstance(context))
    }

    @Test
    fun keysAreHashesWithoutPlaintextPathAndEqualForFileProviderUriAndPath() {
        val path = "storage/emulated/0/Documents/Secret Folder/report 01.pdf"
        val providerUri = Uri.parse(
            "content://${context.packageName}.file_provider/" + Uri.encode(path, "/")
        )

        val key = PdfReadingPositionStore.keyFor(providerUri)

        assertEquals(PathSettingsKeys.sha256Hex(path), key)
        assertEquals(PlaybackPositionStore.keyFor(providerUri), key)
        assertTrue(key.matches(Regex("[0-9a-f]{64}")))
        store.save(key, position())
        val raw = prefs().all.toString()
        assertFalse(raw, raw.contains("Secret"))
        assertFalse(raw, raw.contains("report"))
        assertFalse(raw, raw.contains("storage"))
        // Another app's URI is hashed as a whole and does not collide.
        val external = Uri.parse("content://com.example.provider/doc/1")
        assertEquals(PathSettingsKeys.sha256Hex(external.toString()), PdfReadingPositionStore.keyFor(external))
        assertNotEquals(key, PdfReadingPositionStore.keyFor(external))
    }

    @Test
    fun usesItsOwnPreferencesFileNotTheAppSettings() {
        assertEquals("pdf_reading_positions", PdfReadingPositionStore.PREFS_NAME)
        store.save("k", position())

        assertTrue(prefs().contains("k"))
    }

    @Test
    fun theStartAtTheInitialZoomIsNotWorthStoring() {
        assertFalse(PdfReadingPositionStore.shouldStore(0, 0f, 1f))
        assertFalse(PdfReadingPositionStore.shouldStore(0, 1f, 1.05f))
        assertFalse(PdfReadingPositionStore.shouldStore(0, 0f, 0.96f))
    }

    @Test
    fun anyOtherPositionOrZoomIsWorthStoring() {
        assertTrue(PdfReadingPositionStore.shouldStore(1, 0f, 1f))
        assertTrue(PdfReadingPositionStore.shouldStore(0, 1.5f, 1f))
        assertTrue(PdfReadingPositionStore.shouldStore(0, 0f, 1.06f))
        assertTrue(PdfReadingPositionStore.shouldStore(0, 0f, 0.94f))
    }

    @Test
    fun aPositionOfADocumentWithAnotherPageCountIsNotRestorable() {
        assertNull(PdfReadingPositionStore.restorableOrNull(position(pageCount = 12), 11))
        assertNull(PdfReadingPositionStore.restorableOrNull(position(pageCount = 12), 13))
        assertNull(PdfReadingPositionStore.restorableOrNull(position(pageCount = 12), 0))
    }

    @Test
    fun aPositionOfTheSameDocumentIsRestorableAndItsPageIsClamped() {
        assertEquals(position(), PdfReadingPositionStore.restorableOrNull(position(), 12))
        assertEquals(
            11, PdfReadingPositionStore.restorableOrNull(position(page = 99, pageCount = 12), 12)!!.page
        )
    }
}
