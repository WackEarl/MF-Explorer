/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.ParcelFileDescriptor
import androidx.activity.result.ActivityResult
import androidx.fragment.app.Fragment
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.storage.idleMainLooper
import me.zhanghai.android.files.storage.setUpEditServerTest
import me.zhanghai.android.files.storage.tearDownEditServerTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File

/** The settings screen keeps its state across its own restarts, and takes none from an intent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsActivityRestartTest {
    class TargetProvider : ContentProvider() {
        override fun onCreate() = true
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.parseMode(mode))
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ) = 0

        companion object {
            lateinit var target: File
        }
    }

    @Before
    fun setUp() {
        setUpEditServerTest()
    }

    @After
    fun tearDown() {
        tearDownEditServerTest()
    }

    @Test
    fun stateInTheIntentIsIgnored() {
        val target = File(application.cacheDir, "target.json").apply { writeText("") }
        TargetProvider.target = target
        Robolectric.setupContentProvider(TargetProvider::class.java, "com.example.target")
        val state = savedState("intent")
        val result = ActivityResult(
            Activity.RESULT_OK, Intent().setData(Uri.parse("content://com.example.target/file"))
        )
        assertTrue(addPendingResults(state, result) > 0)
        val intent = settingsIntent()
            .putExtras(state)
            .putExtra("${SettingsActivity::class.java.name}\$Args", state)

        val activity = launch(parcelled(intent)).get()

        assertEquals("", target.readText())
        assertNull(activity.marker("intent"))
    }

    @Test
    fun restartBringsTheStateBack() {
        val restartIntent = restart("restart")

        assertNotNull(launch(restartIntent).get().marker("restart"))
    }

    @Test
    fun restartStateIsUsedOnlyOnce() {
        launch(restart("restart"))

        val activity = launch(settingsIntent()).get()

        assertNull(activity.marker("restart"))
        // A screen that got any state adds no settings fragment of its own.
        assertNotNull(activity.supportFragmentManager.findFragmentById(android.R.id.content))
    }

    @Test
    fun stateFromTheSystemWins() {
        val systemState = savedState("system")
        val restartIntent = restart("restart")

        val activity = Robolectric.buildActivity(SettingsActivity::class.java, restartIntent)
            .setup(systemState)
            .also { idleMainLooper() }
            .get()

        assertNotNull(activity.marker("system"))
        assertNull(activity.marker("restart"))
        assertNull(launch(settingsIntent()).get().marker("restart"))
    }

    private fun settingsIntent() = Intent(application, SettingsActivity::class.java)

    private fun launch(intent: Intent): ActivityController<SettingsActivity> =
        Robolectric.buildActivity(SettingsActivity::class.java, intent)
            .setup()
            .also { idleMainLooper() }

    /** Adds an empty fragment, which only a screen that restored this state has. */
    private fun SettingsActivity.addMarker(tag: String) {
        supportFragmentManager.beginTransaction().add(Fragment(), tag).commitNow()
    }

    private fun SettingsActivity.marker(tag: String): Fragment? =
        supportFragmentManager.findFragmentByTag(tag)

    private fun savedState(marker: String): Bundle {
        val controller = launch(settingsIntent())
        controller.get().addMarker(marker)
        val state = Bundle()
        controller.pause().stop().saveInstanceState(state).destroy()
        return state
    }

    /** Restarts a screen like a theme change does, and returns the intent it started. */
    private fun restart(marker: String): Intent {
        val controller = launch(settingsIntent())
        val activity = controller.get()
        activity.addMarker(marker)
        activity.onThemeChanged(0)
        val intent = shadowOf(activity).nextStartedActivity
        controller.pause().stop().destroy()
        return intent
    }

    private fun parcelled(intent: Intent): Intent {
        val parcel = Parcel.obtain()
        intent.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        return Intent.CREATOR.createFromParcel(parcel).also { parcel.recycle() }
    }

    /** Puts a finished file picker result into every activity result registry in the state. */
    private fun addPendingResults(bundle: Bundle, result: ActivityResult): Int {
        var count = 0
        val keys = bundle.getStringArrayList("KEY_COMPONENT_ACTIVITY_REGISTERED_KEYS")
        if (keys != null) {
            val pendingKey = "KEY_COMPONENT_ACTIVITY_PENDING_RESULT"
            val pending = bundle.getBundle(pendingKey) ?: Bundle()
            for (key in keys.filter { it.endsWith("rq#0") }) {
                pending.putParcelable(key, result)
                ++count
            }
            bundle.putBundle(pendingKey, pending)
        }
        for (key in bundle.keySet().toList()) {
            @Suppress("DEPRECATION")
            (bundle.get(key) as? Bundle)?.let { count += addPendingResults(it, result) }
        }
        return count
    }
}
