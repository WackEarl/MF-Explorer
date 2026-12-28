/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class InstantExtensionsTest {
    private lateinit var defaultTimeZone: TimeZone

    @Before
    fun setUp() {
        defaultTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        setHourSetting(null)
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(defaultTimeZone)
        setHourSetting(null)
    }

    @Test
    fun formatsDateWithYearAndTimeInContextLocale() {
        assertEquals("12.12.26 17:35", format("de"))
        assertEquals("12/12/26 5:35 PM", format("en-US"))
        assertEquals("12/12/2026 17:35", format("en-GB"))
    }

    @Test
    fun followsHourSetting() {
        setHourSetting("24")
        assertEquals("12/12/26 17:35", format("en-US"))
        setHourSetting("12")
        assertEquals("12.12.26 5:35 PM", format("de"))
    }

    @Test
    fun keepsDateAndTimeForToday() {
        val text = Instant.now().formatShort(localizedContext("de"))

        assertTrue(text, Regex("""\d{2}\.\d{2}\.\d{2} \d{2}:\d{2}""").matches(text))
    }

    private fun format(languageTag: String): String =
        Instant.ofEpochMilli(1_797_096_959_000L)
            .formatShort(localizedContext(languageTag))
            // Some locales put a narrow no-break space before AM/PM.
            .replace('\u202F', ' ')

    private fun localizedContext(languageTag: String): Context {
        val app = RuntimeEnvironment.getApplication()
        val configuration = Configuration(app.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(languageTag))
        return app.createConfigurationContext(configuration)
    }

    private fun setHourSetting(value: String?) {
        Settings.System.putString(
            RuntimeEnvironment.getApplication().contentResolver, Settings.System.TIME_12_24, value
        )
    }
}
