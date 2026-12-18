/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.compat

import android.content.Context
import android.os.storage.StorageManager
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Architecture review S-4: verify the cleaned-up compat helpers use public APIs cleanly on minSdk 31+.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HiddenApiCompatCleanupTest {
    @Test
    fun textViewIsSingleLineCompatDelegatesToPublicApi() {
        val textView = TextView(RuntimeEnvironment.getApplication())
        assertFalse(textView.isSingleLineCompat)
        textView.isSingleLine = true
        assertTrue(textView.isSingleLineCompat)
    }

    @Test
    fun storageManagerStorageVolumesCompatDelegatesToPublicApi() {
        val context = RuntimeEnvironment.getApplication()
        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        assertEquals(storageManager.storageVolumes, storageManager.storageVolumesCompat)
    }
}
