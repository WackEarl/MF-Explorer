/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java8.nio.file.Path
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.application

/**
 * Authenticates the path in a home screen shortcut.
 *
 * A pinned shortcut is started by the launcher, which is another app, through the exported
 * OpenFileActivity. Without a check, any other app could start it with the path of a file it
 * cannot read itself. The shortcut intent therefore carries an HMAC-SHA256 of the path, made with
 * a random key that only this app can read. The key is kept in app-private preferences, wrapped
 * with a key of the Android Keystore when that is available.
 * Shortcuts pinned before this token existed are rewritten with it when the app starts.
 */
object ShortcutToken {
    private const val KEY_ALIAS = "mf_explorer_shortcut_token"
    private const val EXTRA_TOKEN = BuildConfig.APPLICATION_ID + ".extra.SHORTCUT_TOKEN"

    fun sign(path: Path): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(key())
        return Base64.encodeToString(
            mac.doFinal(path.toUri().toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP
        )
    }

    /** Adds the token for [path] to a shortcut [intent]. */
    fun attach(intent: Intent, path: Path): Intent = intent.putExtra(EXTRA_TOKEN, sign(path))

    fun hasToken(intent: Intent): Boolean = tokenOf(intent) != null

    /** Whether [intent] carries the token of [path]. */
    fun verify(intent: Intent, path: Path): Boolean {
        val token = tokenOf(intent) ?: return false
        val expected = try {
            sign(path)
        } catch (e: Exception) {
            return false
        }
        return MessageDigest.isEqual(
            token.toByteArray(Charsets.UTF_8), expected.toByteArray(Charsets.UTF_8)
        )
    }

    // An extra of another type must not crash the activity.
    private fun tokenOf(intent: Intent): String? =
        try {
            intent.getStringExtra(EXTRA_TOKEN)
        } catch (e: RuntimeException) {
            null
        }

    @Synchronized
    private fun key(): SecretKey {
        cachedKey?.let { return it }
        val preferences = preferences()
        // Once a key is stored, only that key is used, so that tokens never change. A key wrapped
        // by the Keystore wins over a plain key, which an earlier version may have stored next to
        // it when the Keystore was temporarily unavailable.
        val key = if (preferences.contains(PREF_WRAPPED_KEY)) {
            unwrapKey(preferences)
        } else {
            val plain = plainKey(preferences)
            if (plain != null) {
                // Keep the plain key, and protect it with the Keystore when that works.
                wrapPlainKey(preferences, plain) ?: plain
            } else {
                createKey(preferences)
            }
        }
        return SecretKeySpec(key, "HmacSHA256").also { cachedKey = it }
    }

    private fun unwrapKey(preferences: SharedPreferences): ByteArray {
        val wrapping = wrappingKey() ?: throw IllegalStateException("Keystore unavailable")
        val wrapped = preferences.getString(PREF_WRAPPED_KEY, null)
        val iv = preferences.getString(PREF_WRAPPED_KEY_IV, null)
            ?: throw IllegalStateException("Wrapped key without IV")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, wrapping,
            GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
        )
        return cipher.doFinal(Base64.decode(wrapped, Base64.NO_WRAP))
    }

    private fun plainKey(preferences: SharedPreferences): ByteArray? =
        preferences.getString(PREF_KEY, null)?.let { Base64.decode(it, Base64.NO_WRAP) }

    /** Stores [bytes] wrapped by the Keystore and returns them, or null if that is not possible. */
    private fun wrapPlainKey(preferences: SharedPreferences, bytes: ByteArray): ByteArray? =
        try {
            val wrapping = wrappingKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrapping)
            val wrapped = cipher.doFinal(bytes)
            val committed = preferences.edit()
                .putString(PREF_WRAPPED_KEY, Base64.encodeToString(wrapped, Base64.NO_WRAP))
                .putString(PREF_WRAPPED_KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .remove(PREF_KEY)
                .commit()
            if (committed) bytes else null
        } catch (e: Exception) {
            null
        }

    private fun createKey(preferences: SharedPreferences): ByteArray {
        val bytes = newKeyBytes()
        wrapPlainKey(preferences, bytes)?.let { return it }
        preferences.edit().putString(PREF_KEY, Base64.encodeToString(bytes, Base64.NO_WRAP))
            .commit()
        return bytes
    }

    private fun wrappingKey(): SecretKey? =
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (keyStore.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
            ).apply {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
            }.generateKey()
        } catch (e: Exception) {
            null
        }

    private fun newKeyBytes() = ByteArray(32).also { SecureRandom().nextBytes(it) }

    private fun preferences(): SharedPreferences =
        application.getSharedPreferences("shortcut_token", Context.MODE_PRIVATE)

    private const val PREF_WRAPPED_KEY = "wrapped_key"
    private const val PREF_WRAPPED_KEY_IV = "wrapped_key_iv"
    private const val PREF_KEY = "key"

    @Volatile
    private var cachedKey: SecretKey? = null
}
