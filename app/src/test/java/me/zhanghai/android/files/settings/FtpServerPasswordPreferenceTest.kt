/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import androidx.preference.PreferenceDataStore
import androidx.preference.PreferenceManager
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.util.valueCompat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The FTP server password field used to show the stored cipher text and to store whatever was typed
 * on top of it (architecture review S-4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpServerPasswordPreferenceTest {
    /** AES-GCM with a fixed key, standing in for the Android Keystore, which is not on the JVM. */
    private class TestCipher : SecretCipher {
        private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

        override fun encrypt(plainText: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(plainText)
        }

        override fun decrypt(cipherText: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, cipherText, 0, 12))
            return cipher.doFinal(cipherText, 12, cipherText.size - 12)
        }
    }

    private lateinit var key: String

    // The instance the settings use: it is a lazy that keeps the first test's application.
    private val defaultSharedPreferences: SharedPreferences
        get() = me.zhanghai.android.files.app.defaultSharedPreferences

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        EncryptedSecrets.replaceDefaultForTesting(TestCipher())
        key = application.getString(R.string.pref_key_ftp_server_password)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        // clear() does not notify the setting, which keeps the value of the previous test.
        Settings.FTP_SERVER_PASSWORD.putValue("")
        defaultSharedPreferences.edit().clear().commit()
    }

    @After
    fun tearDown() {
        EncryptedSecrets.resetDefaultForTesting()
    }

    /**
     * Builds the preference as the settings screen does. Its preference manager reads and writes the
     * same preferences as [Settings.FTP_SERVER_PASSWORD], which the lazy default preferences would
     * not guarantee in later tests of the JVM.
     */
    private fun attach(): PasswordPreference {
        val preferenceManager = PreferenceManager(application)
        preferenceManager.preferenceDataStore = object : PreferenceDataStore() {
            override fun getString(key: String, defValue: String?): String? =
                defaultSharedPreferences.getString(key, defValue)

            override fun putString(key: String, value: String?) {
                defaultSharedPreferences.edit().putString(key, value).apply()
            }
        }
        val preference = PasswordPreference(application)
        preference.key = key
        preference.summaryProvider = PasswordPreference.SimpleSummaryProvider
        preferenceManager.createPreferenceScreen(application).addPreference(preference)
        return preference
    }

    @Test
    fun dialogStartsEmptyAlthoughAPasswordIsStored() {
        Settings.FTP_SERVER_PASSWORD.putValue("hunter2")
        val preference = attach()

        assertEquals("", preference.text.orEmpty())
    }

    @Test
    fun appendingToTheDialogTextSetsExactlyTheNewPassword() {
        Settings.FTP_SERVER_PASSWORD.putValue("hunter2")
        val preference = attach()

        preference.text = preference.text.orEmpty() + "X"

        assertEquals("X", Settings.FTP_SERVER_PASSWORD.valueCompat)
    }

    @Test
    fun newPasswordIsStoredEncrypted() {
        val preference = attach()

        preference.text = "secret-2"

        assertEquals("secret-2", Settings.FTP_SERVER_PASSWORD.valueCompat)
        val raw = defaultSharedPreferences.getString(key, null).orEmpty()
        assertTrue(raw, raw.startsWith("mf-encrypted:"))
        assertFalse(raw, raw.contains("secret-2"))
    }

    @Test
    fun emptyInputKeepsTheStoredPassword() {
        Settings.FTP_SERVER_PASSWORD.putValue("hunter2")
        val preference = attach()

        preference.text = ""

        assertEquals("hunter2", Settings.FTP_SERVER_PASSWORD.valueCompat)
    }

    @Test
    fun summaryShowsOneBulletPerCharacterOnlyWhenAPasswordIsSet() {
        val notSet = attach().summary.toString()
        assertFalse(notSet, notSet.contains("\u2022"))

        Settings.FTP_SERVER_PASSWORD.putValue("hunter2")
        val preference = attach()

        assertEquals("\u2022".repeat(7), preference.summary.toString())
    }
}
