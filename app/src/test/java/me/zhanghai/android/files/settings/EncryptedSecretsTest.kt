/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The encrypted strings of the settings, with a cipher that is passed in: no global state. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EncryptedSecretsTest {
    /** AES-GCM with a fixed key, the format of the Keystore cipher: the IV, then the text. */
    private class TestCipher(seed: Byte = 1, private val failEncryption: Boolean = false) :
        SecretCipher {
        private val key = SecretKeySpec(ByteArray(32) { seed }, "AES")

        override fun encrypt(plainText: ByteArray): ByteArray {
            check(!failEncryption) { "Cannot encrypt" }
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

    private val secrets = EncryptedSecrets(TestCipher())

    @Test
    fun aValueIsDecryptedToWhatWasEncrypted() {
        for (value in listOf("hunter2", "Pässwörd ÄÖÜ ß 密码", "")) {
            val stored = secrets.encrypt(value)

            assertEquals(value, secrets.decryptOrNull(stored))
        }
    }

    @Test
    fun onlyTheValueWithThePrefixIsEncrypted() {
        assertTrue(secrets.isEncrypted(secrets.encrypt("x")))
        assertTrue(secrets.isEncrypted("mf-encrypted:AAAA"))
        assertFalse(secrets.isEncrypted("hunter2"))
        assertFalse(secrets.isEncrypted(""))
    }

    @Test
    fun aValueOfAnotherKeyGivesNullAndNoException() {
        val stored = EncryptedSecrets(TestCipher(seed = 2)).encrypt("hunter2")

        assertNull(secrets.decryptOrNull(stored))
    }

    @Test
    fun plainTextGivesNull() {
        assertNull(secrets.decryptOrNull("hunter2"))
    }

    @Test
    fun aCipherThatCannotEncryptLetsTheExceptionThrough() {
        val failing = EncryptedSecrets(TestCipher(failEncryption = true))

        val error = assertThrows(IllegalStateException::class.java) { failing.encrypt("hunter2") }

        assertFalse(error.message.orEmpty().contains("hunter2"))
    }
}
