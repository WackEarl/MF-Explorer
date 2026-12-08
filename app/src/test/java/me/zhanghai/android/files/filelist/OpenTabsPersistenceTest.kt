/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Application
import java8.nio.file.Path
import me.zhanghai.android.files.provider.nfs.NfsFileSystem
import me.zhanghai.android.files.provider.nfs.NfsFileSystemProvider
import me.zhanghai.android.files.provider.nfs.client.Authority
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OpenTabsPersistenceTest {
    private val fileSystems = mutableSetOf<NfsFileSystem>()

    private fun nfsPath(path: String): Path =
        NfsFileSystemProvider.getOrNewFileSystem(
            Authority("10.0.2.2", Authority.PORTMAPPER, "/export", 65534, 65534)
        ).also { fileSystems += it }.getPath(path)

    @After
    fun closeFileSystems() {
        fileSystems.forEach { it.close() }
        fileSystems.clear()
    }

    private class Fixture(
        var enabled: Boolean,
        var stored: OpenTabs? = null,
        var storedUnreadable: Boolean = false,
        restoreDone: Boolean = true
    ) {
        var writes = 0
        val persistence = OpenTabsPersistence(
            { enabled },
            { stored },
            {
                writes++
                stored = it
            },
            { stored != null || storedUnreadable }
        ).also { if (restoreDone) it.markRestoreDone() }
    }

    @Test
    fun savesTabsWhileEnabled() {
        val fixture = Fixture(enabled = true)
        val paths = listOf(nfsPath("/a"), nfsPath("/b"))
        assertTrue(fixture.persistence.save(paths, 1, picking = false))
        assertEquals(OpenTabs(paths, 1), fixture.stored)
        assertEquals(1, fixture.writes)
    }

    @Test
    fun savesNothingWhileDisabled() {
        val fixture = Fixture(enabled = false)
        assertFalse(fixture.persistence.save(listOf(nfsPath("/a")), 0, picking = false))
        assertNull(fixture.stored)
        assertEquals(0, fixture.writes)
    }

    @Test
    fun savesNothingWhilePickingOrWithoutTabs() {
        val fixture = Fixture(enabled = true)
        assertFalse(fixture.persistence.save(listOf(nfsPath("/a")), 0, picking = true))
        assertFalse(fixture.persistence.save(emptyList(), 0, picking = false))
        assertEquals(0, fixture.writes)
    }

    @Test
    fun restoresSavedTabsWhileEnabled() {
        val saved = OpenTabs(listOf(nfsPath("/a"), nfsPath("/b")), 1)
        assertEquals(saved, Fixture(enabled = true, stored = saved).persistence.restorable())
    }

    @Test
    fun restoresNothingWhileDisabledEvenIfSomethingIsStored() {
        val saved = OpenTabs(listOf(nfsPath("/a")), 0)
        assertNull(Fixture(enabled = false, stored = saved).persistence.restorable())
    }

    @Test
    fun restoresNothingFromEmptyOrMissingTabs() {
        assertNull(Fixture(enabled = true).persistence.restorable())
        assertNull(Fixture(enabled = true, stored = OpenTabs(emptyList(), 0)).persistence.restorable())
    }

    @Test
    fun purgeDeletesStoredTabsWhileDisabled() {
        val fixture = Fixture(enabled = false, stored = OpenTabs(listOf(nfsPath("/a")), 0))
        assertTrue(fixture.persistence.purgeIfDisabled())
        assertNull(fixture.stored)
        assertEquals(1, fixture.writes)
    }

    @Test
    fun purgeWritesNothingWhenThereIsNothingToDelete() {
        val fixture = Fixture(enabled = false)
        assertFalse(fixture.persistence.purgeIfDisabled())
        assertEquals(0, fixture.writes)
    }

    @Test
    fun purgeKeepsStoredTabsWhileEnabled() {
        val saved = OpenTabs(listOf(nfsPath("/a")), 0)
        val fixture = Fixture(enabled = true, stored = saved)
        assertFalse(fixture.persistence.purgeIfDisabled())
        assertNotNull(fixture.stored)
        assertEquals(0, fixture.writes)
    }

    @Test
    fun togglingOffAndOnAgainOnlyWritesWhenEnabled() {
        val fixture = Fixture(enabled = true)
        val paths = listOf(nfsPath("/a"))
        fixture.persistence.save(paths, 0, picking = false)
        fixture.enabled = false
        fixture.persistence.purgeIfDisabled()
        fixture.persistence.save(paths, 0, picking = false)
        assertNull(fixture.stored)
        assertEquals(2, fixture.writes)
        fixture.enabled = true
        fixture.persistence.save(paths, 0, picking = false)
        assertEquals(OpenTabs(paths, 0), fixture.stored)
    }

    @Test
    fun enablingWritesTheTabsThatWereOpenWhileDisabled() {
        // The file list does not observe the setting while the settings screen is in front of it,
        // so nothing but onEnabledChanged() can write the tabs when the switch is turned on (F1).
        val fixture = Fixture(enabled = true)
        val paths = listOf(nfsPath("/a"), nfsPath("/b"), nfsPath("/c"))
        fixture.persistence.save(paths, 1, picking = false)
        fixture.enabled = false
        fixture.persistence.onEnabledChanged()
        assertNull(fixture.stored)
        fixture.enabled = true
        assertTrue(fixture.persistence.onEnabledChanged())
        assertEquals(OpenTabs(paths, 1), fixture.stored)
    }

    @Test
    fun enablingWritesTabsOpenedWhileDisabledButOnlyOnEnabling() {
        val fixture = Fixture(enabled = false)
        val paths = listOf(nfsPath("/a"), nfsPath("/b"))
        assertFalse(fixture.persistence.save(paths, 0, picking = false))
        assertNull(fixture.stored)
        assertEquals(0, fixture.writes)
        fixture.enabled = true
        assertTrue(fixture.persistence.onEnabledChanged())
        assertEquals(OpenTabs(paths, 0), fixture.stored)
        assertEquals(1, fixture.writes)
    }

    @Test
    fun enablingWritesTheLatestTabsNotAnEarlierState() {
        val fixture = Fixture(enabled = false)
        fixture.persistence.save(listOf(nfsPath("/a")), 0, picking = false)
        val latest = listOf(nfsPath("/a"), nfsPath("/b"))
        fixture.persistence.save(latest, 1, picking = false)
        fixture.enabled = true
        fixture.persistence.onEnabledChanged()
        assertEquals(OpenTabs(latest, 1), fixture.stored)
    }

    @Test
    fun enablingWritesNothingWithoutRememberedTabs() {
        val fixture = Fixture(enabled = true)
        assertFalse(fixture.persistence.onEnabledChanged())
        assertEquals(0, fixture.writes)
    }

    @Test
    fun enablingWritesNothingAfterForget() {
        val fixture = Fixture(enabled = false)
        fixture.persistence.save(listOf(nfsPath("/a")), 0, picking = false)
        fixture.persistence.forget()
        fixture.enabled = true
        assertFalse(fixture.persistence.onEnabledChanged())
        assertNull(fixture.stored)
    }

    @Test
    fun aPickerNeverReplacesTheRememberedTabs() {
        val fixture = Fixture(enabled = false)
        val paths = listOf(nfsPath("/a"), nfsPath("/b"))
        fixture.persistence.save(paths, 0, picking = false)
        fixture.persistence.save(listOf(nfsPath("/picker")), 0, picking = true)
        fixture.enabled = true
        fixture.persistence.onEnabledChanged()
        assertEquals(OpenTabs(paths, 0), fixture.stored)
    }

    @Test
    fun disablingNeverRewritesTabsWhileTheyChange() {
        val fixture = Fixture(enabled = true)
        fixture.persistence.save(listOf(nfsPath("/a")), 0, picking = false)
        fixture.enabled = false
        fixture.persistence.onEnabledChanged()
        val writesAfterPurge = fixture.writes
        fixture.persistence.save(listOf(nfsPath("/a"), nfsPath("/b")), 1, picking = false)
        assertEquals(writesAfterPurge, fixture.writes)
        assertNull(fixture.stored)
    }

    // Regression tests for the open tabs being gone after the process was killed (#315).

    private fun lines(): MutableList<String> {
        val lines = mutableListOf<String>()
        OpenTabsLog.sink = { lines += it }
        return lines
    }

    @Test
    fun savesNothingBeforeTheRestoreIsDone() {
        val stored = OpenTabs(listOf(nfsPath("/a"), nfsPath("/b"), nfsPath("/c")), 2)
        val fixture = Fixture(enabled = true, stored = stored, restoreDone = false)
        assertFalse(fixture.persistence.save(listOf(nfsPath("/default")), 0, picking = false))
        assertEquals(stored, fixture.stored)
        assertEquals(0, fixture.writes)
    }

    @Test
    fun savesOnceTheRestoreIsDone() {
        val fixture = Fixture(enabled = true, restoreDone = false)
        val paths = listOf(nfsPath("/a"), nfsPath("/b"))
        fixture.persistence.save(paths, 0, picking = false)
        assertNull(fixture.stored)
        fixture.persistence.markRestoreDone()
        assertTrue(fixture.persistence.save(paths, 1, picking = false))
        assertEquals(OpenTabs(paths, 1), fixture.stored)
    }

    @Test
    fun anUnreadableSavedValueIsToldApartFromNothingSaved() {
        val unreadable = Fixture(enabled = true, storedUnreadable = true)
        assertEquals(SavedTabs.None(REASON_UNREADABLE), unreadable.persistence.readSaved())
        assertNull(unreadable.persistence.restorable())
        val missing = Fixture(enabled = true)
        assertEquals(SavedTabs.None(REASON_NOTHING_SAVED), missing.persistence.readSaved())
    }

    @Test
    fun theFallbackAfterAnUnreadableReadKeepsTheSavedTabsUntilTheUserChangesThem() {
        // The stored value cannot be read now, so the file list falls back to one default tab.
        // That single tab must not replace what is stored.
        val fixture = Fixture(enabled = true, storedUnreadable = true)
        fixture.persistence.onFallback(SavedTabs.None(REASON_UNREADABLE))
        assertFalse(fixture.persistence.save(listOf(nfsPath("/default")), 0, picking = false))
        assertEquals(0, fixture.writes)

        // The user opens a tab: the open tabs are what the user wants now.
        fixture.persistence.onUserTabChange()
        fixture.storedUnreadable = false
        val paths = listOf(nfsPath("/default"), nfsPath("/new"))
        assertTrue(fixture.persistence.save(paths, 1, picking = false))
        assertEquals(OpenTabs(paths, 1), fixture.stored)
    }

    @Test
    fun theFallbackWithoutSavedTabsSavesTheDefaultTab() {
        val fixture = Fixture(enabled = true)
        fixture.persistence.onFallback(SavedTabs.None(REASON_NOTHING_SAVED))
        val paths = listOf(nfsPath("/default"))
        assertTrue(fixture.persistence.save(paths, 0, picking = false))
        assertEquals(OpenTabs(paths, 0), fixture.stored)
    }

    @Test
    fun logsSavesAndFallbacksWithCountsAndReasonsOnly() {
        val lines = lines()
        val fixture = Fixture(enabled = true, storedUnreadable = true)
        fixture.persistence.onFallback(SavedTabs.None(REASON_UNREADABLE))
        fixture.persistence.save(listOf(nfsPath("/secret/photos")), 0, picking = false)
        assertEquals(
            listOf(
                "restore source=fallback reason=saved_unreadable keepSaved=true",
                "save tabs=1 selected=0 result=skipped_keeps_saved_tabs"
            ),
            lines
        )
    }

    @Test
    fun switchingTheSettingBackOnDoesNotWriteTheSkippedFallbackTab() {
        // The stored value cannot be read, and the file list fell back to one default tab, which
        // was not saved. Remembering it anyway would write it once the setting is switched back on.
        val fixture = Fixture(enabled = true, storedUnreadable = true)
        fixture.persistence.onFallback(SavedTabs.None(REASON_UNREADABLE))
        assertFalse(fixture.persistence.save(listOf(nfsPath("/default")), 0, picking = false))

        fixture.enabled = false
        fixture.persistence.onEnabledChanged()
        val writesAfterOff = fixture.writes
        fixture.enabled = true
        assertFalse(fixture.persistence.onEnabledChanged())
        assertEquals(writesAfterOff, fixture.writes)
        assertNull(fixture.stored)
    }
}
