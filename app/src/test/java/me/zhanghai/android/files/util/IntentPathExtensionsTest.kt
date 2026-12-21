/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.content.Intent
import java.io.Serializable
import java.net.URI
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The list of files that the image viewer gets is read from an intent that another app can send to
 * the exported viewer. It must hold plain strings, and anything else under its keys is no list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IntentPathExtensionsTest {
    private val oldKey = "${BuildConfig.APPLICATION_ID}.extra.PATH_URI_LIST"
    private val newKey = "${BuildConfig.APPLICATION_ID}.extra.PATH_URIS"

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    @Test
    fun pathListSurvivesARoundTrip() {
        val paths = listOf(
            Paths.get("/storage/emulated/0/a.jpg"), Paths.get("/storage/emulated/0/b.jpg")
        )
        val intent = Intent().also { it.extraPathList = paths }
        assertEquals(paths, intent.extraPathList)
    }

    @Test
    fun pathListIsStoredAsPlainStrings() {
        val intent = Intent().also {
            it.extraPathList = listOf(Paths.get("/storage/emulated/0/a.jpg"))
        }
        val extras = intent.extras!!
        val key = extras.keySet().single { it.endsWith("PATH_URIS") }
        @Suppress("DEPRECATION")
        assertTrue(extras.get(key) is Array<*>)
        assertEquals(listOf("file:///storage/emulated/0/a.jpg"), intent.getStringArrayExtra(key)!!.toList())
        for (name in extras.keySet()) {
            @Suppress("DEPRECATION")
            val value = extras.get(name)
            val plain = value is String || value is Array<*> || value is Number || value is Boolean
            assertTrue("$name holds a ${value?.javaClass}", !(value is Serializable) || plain)
        }
    }

    @Test
    fun aForeignSerializableUnderTheOldKeyIsIgnored() {
        val intent = Intent().putExtra(oldKey, HashMap<String, String>() as Serializable)
        assertEquals(emptyList<Any>(), intent.extraPathList)
    }

    @Test
    fun aForeignSerializableUnderTheNewKeyIsIgnored() {
        val intent = Intent().putExtra(newKey, arrayListOf(URI("file:///x")) as Serializable)
        assertEquals(emptyList<Any>(), intent.extraPathList)
    }

    @Test
    fun unparsableUrisAreDropped() {
        val intent = Intent().putExtra(newKey, arrayOf("file:///storage/a.jpg", "::not a uri::"))
        assertEquals(listOf(Paths.get("/storage/a.jpg")), intent.extraPathList)
    }
}
