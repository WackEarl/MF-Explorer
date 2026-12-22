/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.util.Base64
import me.zhanghai.android.files.util.logFailure

/**
 * Reads and writes strings encrypted with [cipher]. The cipher comes by constructor, see
 * `docs/adr/0001-dependencies-by-constructor.md`; [default] is the one instance of the app, which
 * uses the Android Keystore.
 */
class EncryptedSecrets private constructor(private val cipherSource: () -> SecretCipher) {
    constructor(cipher: SecretCipher) : this({ cipher })

    private val cipher: SecretCipher get() = cipherSource()

    fun isEncrypted(stored: String): Boolean = stored.startsWith(PREFIX)

    /** @throws Exception if the value cannot be encrypted. Nothing is returned in plain text. */
    fun encrypt(plainText: String): String =
        PREFIX + Base64.encodeToString(
            cipher.encrypt(plainText.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP
        )

    /**
     * @return the decrypted value, or null if [stored] is not encrypted or cannot be decrypted,
     *   e.g. because the Keystore key was lost or invalidated.
     */
    fun decryptOrNull(stored: String): String? {
        if (!isEncrypted(stored)) {
            return null
        }
        return try {
            val cipherText = Base64.decode(stored.substring(PREFIX.length), Base64.NO_WRAP)
            String(cipher.decrypt(cipherText), Charsets.UTF_8)
        } catch (e: Exception) {
            e.logFailure(LOG_TAG, "Cannot decrypt stored secrets")
            null
        }
    }

    companion object {
        private const val PREFIX = "mf-encrypted:"
        private const val LOG_TAG = "EncryptedSecrets"

        @Volatile
        private var cipherForTesting: SecretCipher? = null

        /**
         * The one instance of the app. It is created once, because the settings keep it, and asks
         * for its cipher on every use: the Android Keystore, which is only touched then (it is not
         * there on the JVM of a unit test), unless a test replaced it.
         */
        val default: EncryptedSecrets = EncryptedSecrets { cipherForTesting ?: KeystoreSecretCipher }

        /**
         * For tests that reach the secrets through a production singleton such as `Settings.*`,
         * which keeps [default] for good. A test that builds its own objects passes its own
         * [EncryptedSecrets] instead.
         */
        internal fun replaceDefaultForTesting(cipher: SecretCipher) {
            cipherForTesting = cipher
        }

        internal fun resetDefaultForTesting() {
            cipherForTesting = null
        }
    }
}
