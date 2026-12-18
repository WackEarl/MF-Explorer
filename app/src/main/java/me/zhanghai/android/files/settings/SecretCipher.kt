/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts small secrets that are kept in the app's preferences. */
interface SecretCipher {
    /** @throws Exception if the secret cannot be encrypted. */
    fun encrypt(plainText: ByteArray): ByteArray

    /** @throws Exception if [cipherText] cannot be decrypted, e.g. because the key is gone. */
    fun decrypt(cipherText: ByteArray): ByteArray
}

/**
 * AES-GCM with a key that lives in the Android Keystore and never leaves it. Every encryption
 * uses a fresh random IV, which is stored in front of the cipher text.
 */
object KeystoreSecretCipher : SecretCipher {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "settings_secrets"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128

    private val lock = Any()

    override fun encrypt(plainText: ByteArray): ByteArray =
        synchronized(lock) {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            check(iv.size == IV_LENGTH) { "Unexpected IV length ${iv.size}" }
            iv + cipher.doFinal(plainText)
        }

    override fun decrypt(cipherText: ByteArray): ByteArray =
        synchronized(lock) {
            require(cipherText.size > IV_LENGTH) { "Cipher text too short" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE, getOrCreateKey(),
                GCMParameterSpec(TAG_LENGTH_BITS, cipherText, 0, IV_LENGTH)
            )
            cipher.doFinal(cipherText, IV_LENGTH, cipherText.size - IV_LENGTH)
        }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}

/** The cipher used for stored secrets. Tests replace it because the Keystore is not on the JVM. */
object SecretCiphers {
    @Volatile
    var default: SecretCipher = KeystoreSecretCipher
}
