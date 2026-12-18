/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.util.Base64
import me.zhanghai.android.files.util.logFailure

/** Reads and writes strings encrypted with [SecretCiphers.default]. */
object EncryptedSecrets {
    private const val PREFIX = "mf-encrypted:"

    fun isEncrypted(stored: String): Boolean = stored.startsWith(PREFIX)

    /** @throws Exception if the value cannot be encrypted. Nothing is returned in plain text. */
    fun encrypt(plainText: String): String =
        PREFIX + Base64.encodeToString(
            SecretCiphers.default.encrypt(plainText.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP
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
            String(SecretCiphers.default.decrypt(cipherText), Charsets.UTF_8)
        } catch (e: Exception) {
            e.logFailure(LOG_TAG, "Cannot decrypt stored secrets")
            null
        }
    }

    private const val LOG_TAG = "EncryptedSecrets"
}
