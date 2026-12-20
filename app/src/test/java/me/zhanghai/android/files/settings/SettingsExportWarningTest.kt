/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import me.zhanghai.android.files.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The export leaves out all credentials, so the dialog shown before exporting must not claim
 * that the file holds them in plain text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsExportWarningTest {
    private fun warning(): String =
        RuntimeEnvironment.getApplication().getString(R.string.settings_export_password_warning)

    @Test
    fun englishWarningDoesNotClaimPlainTextCredentials() {
        val text = warning()
        assertFalse(text, text.contains("plain text", ignoreCase = true))
        assertTrue(text, text.contains("no passwords"))
    }

    @Test
    @Config(sdk = [35], qualifiers = "de")
    fun germanWarningDoesNotClaimPlainTextCredentials() {
        val text = warning()
        assertFalse(text, text.contains("Klartext", ignoreCase = true))
        assertTrue(text, text.contains("keine Passwörter"))
    }
}
