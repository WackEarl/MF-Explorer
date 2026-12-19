/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.app.Application
import android.content.Context
import android.net.Uri
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.file.fileProviderUri
import org.junit.Assert.assertSame
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.nfs.NfsFileSystem
import me.zhanghai.android.files.provider.nfs.NfsFileSystemProvider
import me.zhanghai.android.files.provider.nfs.client.Authority
import me.zhanghai.android.files.settings.PathSettingsKeys
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaybackPositionStoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val fileSystems = mutableSetOf<NfsFileSystem>()
    private lateinit var store: PlaybackPositionStore

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        PlaybackPositionStore.resetInstanceForTesting()
        store = PlaybackPositionStore.getInstance(context)
        store.clear()
    }

    @After
    fun tearDown() {
        store.clear()
        fileSystems.forEach { it.close() }
        fileSystems.clear()
    }

    private fun nfsPath(host: String, export: String, path: String) =
        NfsFileSystemProvider.getOrNewFileSystem(
            Authority(host, Authority.PORTMAPPER, export, 65534, 65534)
        ).also { fileSystems += it }.getPath(path)

    @Test
    fun ignoresFilesShorterThanFiveMinutes() {
        val key = PathSettingsKeys.sha256Hex("file:///storage/emulated/0/short.mp4")

        store.save(key, positionMs = 60_000L, durationMs = PlaybackPositionStore.MIN_DURATION_MS - 1L)
        assertNull(store.get(key))

        store.save(key, positionMs = 60_000L, durationMs = PlaybackPositionStore.MIN_DURATION_MS)
        assertEquals(60_000L, store.get(key))
    }

    @Test
    fun unknownDurationDoesNotOverwriteSavedPosition() {
        val key = PathSettingsKeys.sha256Hex("file:///storage/emulated/0/movie.mp4")
        store.save(key, positionMs = 120_000L, durationMs = 600_000L)

        store.save(key, positionMs = 0L, durationMs = 0L)
        store.save(key, positionMs = 0L, durationMs = Long.MIN_VALUE + 1L)

        assertEquals(120_000L, store.get(key))
    }

    @Test
    fun belowTenSecondsIsNotSavedAndDeletesExistingEntry() {
        val key = PathSettingsKeys.sha256Hex("file:///storage/emulated/0/podcast.mp3")

        store.save(key, positionMs = PlaybackPositionStore.MIN_POSITION_MS - 1L, durationMs = 600_000L)
        assertNull(store.get(key))

        store.save(key, positionMs = PlaybackPositionStore.MIN_POSITION_MS, durationMs = 600_000L)
        assertEquals(PlaybackPositionStore.MIN_POSITION_MS, store.get(key))

        store.save(key, positionMs = 9_999L, durationMs = 600_000L)
        assertNull(store.get(key))
    }

    @Test
    fun lastFivePercentClearsSavedPosition() {
        val key = PathSettingsKeys.sha256Hex("file:///storage/emulated/0/episode.mkv")
        val fiveMinutes = PlaybackPositionStore.MIN_DURATION_MS
        val ninetyFivePercent = 285_000L

        store.save(key, positionMs = ninetyFivePercent - 1L, durationMs = fiveMinutes)
        assertEquals(ninetyFivePercent - 1L, store.get(key))

        store.save(key, positionMs = ninetyFivePercent, durationMs = fiveMinutes)
        assertNull(store.get(key))

        store.save(key, positionMs = 569_999L, durationMs = 600_000L)
        assertEquals(569_999L, store.get(key))

        store.save(key, positionMs = 570_000L, durationMs = 600_000L)
        assertNull(store.get(key))
    }

    @Test
    fun lruEvictsLeastRecentlyUsedEntries() {
        val prefs = context.getSharedPreferences("playback_positions_lru_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val bounded = PlaybackPositionStore(prefs, maxEntries = 3)

        val keyA = PathSettingsKeys.sha256Hex("file:///a.mp4")
        val keyB = PathSettingsKeys.sha256Hex("file:///b.mp4")
        val keyC = PathSettingsKeys.sha256Hex("file:///c.mp4")
        val keyD = PathSettingsKeys.sha256Hex("file:///d.mp4")
        val keyE = PathSettingsKeys.sha256Hex("file:///e.mp4")

        bounded.save(keyA, 60_000L, 600_000L)
        bounded.save(keyB, 70_000L, 600_000L)
        bounded.save(keyC, 80_000L, 600_000L)
        // Touch A via get() so B becomes the least recently used entry.
        assertEquals(60_000L, bounded.get(keyA))

        bounded.save(keyD, 90_000L, 600_000L)
        assertNull(bounded.get(keyB))
        assertEquals(60_000L, bounded.get(keyA))
        assertEquals(80_000L, bounded.get(keyC))
        assertEquals(90_000L, bounded.get(keyD))

        // Simulate a process restart with a fresh store over the same preferences.
        val reloaded = PlaybackPositionStore(prefs, maxEntries = 3)
        reloaded.save(keyE, 100_000L, 600_000L)
        assertNull(reloaded.get(keyA))
        assertEquals(80_000L, reloaded.get(keyC))
        assertEquals(90_000L, reloaded.get(keyD))
        assertEquals(100_000L, reloaded.get(keyE))
        assertEquals(3, prefs.all.size)
        prefs.edit().clear().commit()
    }

    @Test
    fun defaultLimitCapsAtFiveHundredEntries() {
        val prefs = context.getSharedPreferences(
            PlaybackPositionStore.PREFS_NAME, Context.MODE_PRIVATE
        )
        for (index in 1..505) {
            val key = PathSettingsKeys.sha256Hex("file:///video-$index.mp4")
            store.save(key, 60_000L + index, 600_000L)
        }
        assertEquals(PlaybackPositionStore.DEFAULT_MAX_ENTRIES, prefs.all.size)
        for (index in 1..5) {
            assertNull(store.get(PathSettingsKeys.sha256Hex("file:///video-$index.mp4")))
        }
        for (index in 6..505) {
            assertEquals(
                60_000L + index,
                store.get(PathSettingsKeys.sha256Hex("file:///video-$index.mp4"))
            )
        }
    }

    @Test
    fun keysUsePathSettingsSha256WithoutStoringPlaintextPaths() {
        val localPath = Paths.get("/storage/emulated/0/Movies/Secret Folder/clip 01.mp4")
        assertEquals(PathSettingsKeys.suffixFor(localPath), PlaybackPositionStore.keyFor(localPath))
        assertEquals(
            PlaybackPositionStore.keyFor(localPath),
            PlaybackPositionStore.keyFor(localPath.fileProviderUri)
        )

        val nfsFirst = nfsPath("10.0.2.2", "/export", "/Movies/secret clip.mp4")
        val nfsSecond = nfsPath("192.168.0.233", "/export", "/Movies/secret clip.mp4")
        assertEquals(PathSettingsKeys.suffixFor(nfsFirst), PlaybackPositionStore.keyFor(nfsFirst))
        assertEquals(
            PlaybackPositionStore.keyFor(nfsFirst),
            PlaybackPositionStore.keyFor(nfsFirst.fileProviderUri)
        )
        assertNotEquals(
            PlaybackPositionStore.keyFor(nfsFirst),
            PlaybackPositionStore.keyFor(nfsSecond)
        )

        val externalUri = Uri.parse("content://com.example.documents/private/holiday.mp4")
        val externalKey = PlaybackPositionStore.keyFor(externalUri)
        assertTrue(PathSettingsKeys.isHashedSuffix(externalKey))

        store.save(PlaybackPositionStore.keyFor(localPath), 120_000L, 600_000L)
        store.save(PlaybackPositionStore.keyFor(nfsFirst), 180_000L, 600_000L)
        store.save(externalKey, 240_000L, 600_000L)

        val prefs = context.getSharedPreferences(
            PlaybackPositionStore.PREFS_NAME, Context.MODE_PRIVATE
        )
        for ((k, v) in prefs.all) {
            assertTrue("Expected hashed key, got $k", PathSettingsKeys.isHashedSuffix(k))
            val text = "$k=$v"
            assertFalse(text, "Secret" in text || "holiday" in text || "10.0.2.2" in text)
        }
    }

    @Test
    fun malformedPreferenceEntryIsIgnoredAndRemoved() {
        val prefs = context.getSharedPreferences(
            PlaybackPositionStore.PREFS_NAME, Context.MODE_PRIVATE
        )
        val key = PathSettingsKeys.sha256Hex("file:///corrupt.mp4")
        prefs.edit().putString(key, "not-a-valid-entry").commit()
        // The index is built once per process, from what is on disk then.
        PlaybackPositionStore.resetInstanceForTesting()
        store = PlaybackPositionStore.getInstance(context)

        assertNull(store.get(key))
        assertFalse(prefs.contains(key))
    }

    private fun prefs() =
        context.getSharedPreferences(PlaybackPositionStore.PREFS_NAME, Context.MODE_PRIVATE)

    @Test
    fun getInstanceIsASingleton() {
        assertSame(store, PlaybackPositionStore.getInstance(context))
    }

    @Test
    fun aPositionBeyondTheSavedDurationIsDroppedOnLoad() {
        val key = PathSettingsKeys.sha256Hex("file:///replaced.mp4")
        // Written by hand: save() itself never stores a finished position.
        prefs().edit().putString(key, "590000:1:600000").commit()
        PlaybackPositionStore.resetInstanceForTesting()
        val reloaded = PlaybackPositionStore.getInstance(context)

        assertNull(reloaded.get(key))
        assertFalse(prefs().contains(key))
    }

    @Test
    fun validateDropsAPositionBeyondTheActualDuration() {
        val key = PathSettingsKeys.sha256Hex("file:///shorter-now.mp4")
        store.save(key, 400_000L, 600_000L)

        assertTrue(store.validate(key, 400_000L, 600_000L))
        assertTrue(store.validate(key, 400_000L, C_TIME_UNKNOWN))
        assertEquals(400_000L, store.get(key))
        // The file was replaced by one of 5 minutes: 400 s is past its end.
        assertFalse(store.validate(key, 400_000L, 300_000L))
        assertNull(store.get(key))
        assertFalse(prefs().contains(key))
        // Inside the finished zone of the new duration counts as beyond too.
        store.save(key, 290_000L, 600_000L)
        assertFalse(store.validate(key, 290_000L, 300_000L))
        assertNull(store.get(key))
    }

    @Test
    fun aNewInstanceAfterProcessDeathReadsThePersistedPositions() {
        val key = PathSettingsKeys.sha256Hex("file:///survives.mp4")
        store.save(key, 123_000L, 600_000L)
        PlaybackPositionStore.resetInstanceForTesting()

        val afterRestart = PlaybackPositionStore.getInstance(context)
        assertEquals(123_000L, afterRestart.get(key))
    }

    @Test
    fun anEntryOfTheFirstVersionWithoutDurationIsStillRead() {
        val key = PathSettingsKeys.sha256Hex("file:///old-format.mp4")
        prefs().edit().putString(key, "77000:3").commit()
        PlaybackPositionStore.resetInstanceForTesting()

        assertEquals(77_000L, PlaybackPositionStore.getInstance(context).get(key))
    }

    @Test
    fun keyForFallsBackToTheWholeUri() {
        val external = Uri.parse("content://com.example.documents/a/b.mp4")
        assertEquals(
            PathSettingsKeys.sha256Hex(external.toString()), PlaybackPositionStore.keyFor(external)
        )
        val file = Uri.parse("file:///storage/emulated/0/c.mp4")
        assertEquals(PathSettingsKeys.sha256Hex(file.toString()), PlaybackPositionStore.keyFor(file))
        // A URI of this app's provider without a path has nothing to decode.
        val emptyProvider = Uri.parse("content://${BuildConfig.FILE_PROVIDER_AUTHORITY}")
        assertEquals(
            PathSettingsKeys.sha256Hex(emptyProvider.toString()),
            PlaybackPositionStore.keyFor(emptyProvider)
        )
    }

    private companion object {
        const val C_TIME_UNKNOWN = 0L
    }
}
