/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

@file:Suppress("MatchingDeclarationName") // helpers plus one class; the file is named after the helpers

package me.zhanghai.android.files.storage

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.view.View
import androidx.annotation.IdRes
import com.google.android.material.textfield.TextInputEditText
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.EncryptedSecrets
import me.zhanghai.android.files.settings.SecretCipher
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.valueCompat
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Shared helpers for the tests of the edit-server screens. Call [setUpEditServerTest] from
 * `@Before` and [tearDownEditServerTest] from `@After`.
 */

/** AES-GCM with a fixed key, standing in for the Android Keystore, which is not on the JVM. */
/** A different [seed] is a different key: what one encrypted, the other cannot read. */
class FakeSecretCipher(seed: Int = 0) : SecretCipher {
    private val key = SecretKeySpec(ByteArray(32) { (it + seed).toByte() }, "AES")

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

fun setUpEditServerTest() {
    Class.forName("me.zhanghai.android.files.app.AppProviderKt")
        .getDeclaredField("application")
        .apply { isAccessible = true }
        .set(null, RuntimeEnvironment.getApplication())
    EncryptedSecrets.replaceDefaultForTesting(FakeSecretCipher())
    defaultSharedPreferences.edit().clear().commit()
    // Settings initializes Paths, which needs the file system provider installed first.
    if (!FileSystemProviders.isInstalled) {
        FileSystemProviders.install()
    }
    // Settings.STORAGES is a static SettingLiveData that keeps its value across tests, and clear()
    // above does not notify it: reset it, or a test sees the servers of the test before it.
    Settings.STORAGES.putValue(emptyList())
}

fun tearDownEditServerTest() {
    EncryptedSecrets.resetDefaultForTesting()
}

inline fun <reified A : Activity, reified Args : ParcelableArgs> launchEditServer(
    args: Args
): ActivityController<A> =
    Robolectric.buildActivity(A::class.java, Intent(application, A::class.java).putArgs(args))
        .create().start().resume().visible()
        .also { idleMainLooper() }

fun idleMainLooper() {
    shadowOf(Looper.getMainLooper()).idle()
}

fun storedStorages(): List<Storage> = Settings.STORAGES.valueCompat

fun setText(activity: Activity, @IdRes id: Int, value: String) {
    activity.findViewById<TextInputEditText>(id).setText(value)
    idleMainLooper()
}

fun click(activity: Activity, @IdRes id: Int) {
    activity.findViewById<View>(id).performClick()
    idleMainLooper()
}
