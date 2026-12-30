/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import android.net.Uri
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.sftp.client.HostKeys
import me.zhanghai.android.files.util.valueCompat
import android.os.Parcel
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.util.toBase64
import me.zhanghai.android.files.util.use
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A settings file the user picks may only set the settings this app knows, with the type it
 * expects: unknown keys are ignored, a known key with a wrong type or value makes the whole file
 * invalid, and the FTP server settings and the SFTP host keys of this device are never replaced
 * (architecture review #217: S-3, B-10 type part).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTransferAllowlistTest {
    // Not defaultSharedPreferences: that is a lazy that keeps the first test's application.
    // The instance the settings transfer uses.
    private val defaultSharedPreferences: SharedPreferences
        get() = me.zhanghai.android.files.app.defaultSharedPreferences

    private val pathPreferences: SharedPreferences
        get() = application.getSharedPreferences(
            "${PreferenceManagerCompat.getDefaultSharedPreferencesName(application)}_path",
            PreferenceManagerCompat.defaultSharedPreferencesMode
        )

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

    @Before
    fun setUp() {
        EncryptedSecrets.replaceDefaultForTesting(TestCipher())
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        defaultSharedPreferences.edit().clear().commit()
        pathPreferences.edit().clear().commit()
        HostKeys.replaceText(null)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    @After
    fun tearDown() {
        EncryptedSecrets.resetDefaultForTesting()
        // Removing a key (unlike clear) tells the live settings of the app, which outlive the test,
        // so that the values these tests import do not leak into other tests.
        val editor = defaultSharedPreferences.edit()
        (SettingsTransfer.importableKeys().keys + SettingsTransfer.excludedKeys())
            .forEach { editor.remove(it) }
        editor.commit()
    }

    private fun key(resId: Int): String = application.getString(resId)

    private fun entry(type: String, value: Any): JSONObject =
        JSONObject().put("t", type).put("v", value)

    private fun settingsFile(
        preferences: Map<String, JSONObject> = emptyMap(),
        pathPreferences: Map<String, JSONObject> = emptyMap(),
        sftpHostKeys: String? = null
    ): String =
        JSONObject()
            .put("format", 1)
            .put("preferences", JSONObject(preferences))
            .put("pathPreferences", JSONObject(pathPreferences))
            .put("sftpHostKeys", sftpHostKeys ?: JSONObject.NULL)
            .toString()

    private fun assertInvalid(text: String) {
        try {
            SettingsTransfer.importFrom(text)
        } catch (e: SettingsTransfer.TransferException) {
            assertEquals(SettingsTransfer.TransferException.Kind.INVALID, e.kind)
            return
        }
        fail("Expected a TransferException of kind INVALID")
    }

    private fun assertInvalidAndUnchanged(text: String) {
        val before = defaultSharedPreferences.all to pathPreferences.all
        assertInvalid(text)
        assertEquals(before, defaultSharedPreferences.all to pathPreferences.all)
    }

    @Test
    fun anUnknownKeyIsNotImported() {
        val hiddenKey = key(R.string.pref_key_file_list_show_hidden_files)

        SettingsTransfer.importFrom(
            settingsFile(
                mapOf(
                    "key_evil_test" to entry("string", "payload"),
                    hiddenKey to entry("boolean", true)
                )
            )
        )

        assertTrue(defaultSharedPreferences.getBoolean(hiddenKey, false))
        assertFalse(defaultSharedPreferences.contains("key_evil_test"))
    }

    @Test
    fun aKnownKeyWithTheWrongTypeIsInvalid() {
        val trashKey = key(R.string.pref_key_trash_enabled)
        defaultSharedPreferences.edit().putBoolean(trashKey, true).commit()

        assertInvalidAndUnchanged(
            settingsFile(mapOf(trashKey to entry("string", "yes")))
        )
    }

    @Test
    fun aKnownKeyWithAValueOutOfRangeIsInvalid() {
        val daysKey = key(R.string.pref_key_trash_auto_empty_days)
        val speedKey = key(R.string.pref_key_video_player_speed)

        for (days in listOf(-1, 100000)) {
            assertInvalidAndUnchanged(settingsFile(mapOf(daysKey to entry("int", days))))
        }
        for (speed in listOf("0", "-1.5", "NaN", "Infinity", "17")) {
            assertInvalidAndUnchanged(settingsFile(mapOf(speedKey to entry("float", speed))))
        }
    }

    @Test
    fun aKnownKeyWithAValueInRangeIsImported() {
        val daysKey = key(R.string.pref_key_trash_auto_empty_days)
        val speedKey = key(R.string.pref_key_video_player_speed)

        SettingsTransfer.importFrom(
            settingsFile(
                mapOf(daysKey to entry("int", 3650), speedKey to entry("float", "16.0"))
            )
        )

        assertEquals(3650, defaultSharedPreferences.getInt(daysKey, -1))
        assertEquals(16f, defaultSharedPreferences.getFloat(speedKey, 0f), 0f)
    }

    @Test
    fun readRejectsAKnownKeyWithTheWrongTypeAlready() {
        val uri = Uri.parse("content://test.settings/wrong-type")
        val text = settingsFile(
            mapOf(key(R.string.pref_key_trash_enabled) to entry("string", "yes"))
        )
        shadowOf(application.contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(text.toByteArray()))

        try {
            SettingsTransfer.read(uri)
            fail("Expected a TransferException")
        } catch (e: SettingsTransfer.TransferException) {
            assertEquals(SettingsTransfer.TransferException.Kind.INVALID, e.kind)
        }
    }

    @Test
    fun ftpServerSettingsAndHostKeysAreNotImported() {
        val anonymousKey = key(R.string.pref_key_ftp_server_anonymous_login)
        val writableKey = key(R.string.pref_key_ftp_server_writable)
        val homeKey = key(R.string.pref_key_ftp_server_home_directory)
        val usernameKey = key(R.string.pref_key_ftp_server_username)
        val portKey = key(R.string.pref_key_ftp_server_port)
        val passwordKey = key(R.string.pref_key_ftp_server_password)
        // The home directory is a parcel value, which the live settings of the app parse on a change.
        Settings.FTP_SERVER_HOME_DIRECTORY.putValue(Paths.get("/device/home"))
        val homeBefore = defaultSharedPreferences.getString(homeKey, null)
        defaultSharedPreferences.edit()
            .putBoolean(anonymousKey, false)
            .putBoolean(writableKey, false)
            .putString(usernameKey, "device-user")
            .putInt(portKey, 2121)
            .commit()
        HostKeys.replaceText("device.example.test\\:22=device-fingerprint\n")

        SettingsTransfer.importFrom(
            settingsFile(
                mapOf(
                    anonymousKey to entry("boolean", true),
                    writableKey to entry("boolean", true),
                    homeKey to entry("string", "/"),
                    usernameKey to entry("string", "attacker"),
                    portKey to entry("int", 21),
                    passwordKey to entry("string", "attacker-password")
                ),
                sftpHostKeys = "evil.example.test\\:22=attacker-fingerprint\n"
            )
        )

        assertFalse(defaultSharedPreferences.getBoolean(anonymousKey, true))
        assertFalse(defaultSharedPreferences.getBoolean(writableKey, true))
        assertEquals(homeBefore, defaultSharedPreferences.getString(homeKey, null))
        assertEquals("device-user", defaultSharedPreferences.getString(usernameKey, null))
        assertEquals(2121, defaultSharedPreferences.getInt(portKey, 0))
        assertFalse(defaultSharedPreferences.contains(passwordKey))
        assertEquals(
            "device.example.test\\:22=device-fingerprint\n", HostKeys.exportText()
        )
    }

    @Test
    fun everySettingIsClassified() {
        val keys = Settings::class.java.declaredFields
            .filter { SettingLiveData::class.java.isAssignableFrom(it.type) }
            .map { field ->
                field.isAccessible = true
                (field.get(null) as SettingLiveData<*>).key
            }
        assertTrue("no settings found by reflection", keys.size > 30)

        val importable = SettingsTransfer.importableKeys().keys
        val excluded = SettingsTransfer.excludedKeys()
        assertEquals(
            "a key is both importable and excluded", emptySet<String>(), importable intersect excluded
        )
        val unclassified = keys.filter { it !in importable && it !in excluded }
        assertEquals(
            "settings in neither the importable table nor the exclusion list",
            emptyList<String>(), unclassified
        )
        val unknown = importable.filter { it !in keys }
        assertEquals("importable keys that are no setting", emptyList<String>(), unknown)
    }

    private val viewTypeKey get() = key(R.string.pref_key_file_list_view_type)
    private val sortOptionsKey get() = key(R.string.pref_key_file_list_sort_options)
    private val hexSuffix = "a".repeat(64)

    @Test
    fun pathPreferencesOnlyAcceptViewAndSortKeys() {
        val sortOptions = Parcel.obtain().use { parcel ->
            parcel.writeValue(
                FileSortOptions(FileSortOptions.By.SIZE, FileSortOptions.Order.DESCENDING, false)
            )
            parcel.marshall().toBase64().value
        }
        SettingsTransfer.importFrom(
            settingsFile(
                pathPreferences = mapOf(
                    "${viewTypeKey}_$hexSuffix" to entry("string", "1"),
                    "${sortOptionsKey}_$hexSuffix" to entry("string", sortOptions)
                )
            )
        )
        assertEquals("1", pathPreferences.getString("${viewTypeKey}_$hexSuffix", null))
        assertEquals(sortOptions, pathPreferences.getString("${sortOptionsKey}_$hexSuffix", null))

        val foreign = key(R.string.pref_key_storages)
        val bad = listOf(
            "${foreign}_$hexSuffix" to entry("string", "x"),
            viewTypeKey to entry("string", "x"),
            "${viewTypeKey}_" to entry("string", "x"),
            "${viewTypeKey}_$hexSuffix" to entry("int", 1),
            "${viewTypeKey}_${"x".repeat(2049)}" to entry("string", "x")
        )
        for ((badKey, value) in bad) {
            assertInvalidAndUnchanged(settingsFile(pathPreferences = mapOf(badKey to value)))
        }
    }

    /** The settings read with `toInt()` of the stored text, as in [EnumSettingLiveData]. */
    private val enumSettings: List<Pair<Int, SettingLiveData<*>>>
        get() = listOf(
            R.string.pref_key_file_list_view_type to Settings.FILE_LIST_VIEW_TYPE,
            R.string.pref_key_theme_color to Settings.THEME_COLOR,
            R.string.pref_key_night_mode to Settings.NIGHT_MODE,
            R.string.pref_key_file_name_ellipsize to Settings.FILE_NAME_ELLIPSIZE,
            R.string.pref_key_root_strategy to Settings.ROOT_STRATEGY,
            R.string.pref_key_open_apk_default_action to Settings.OPEN_APK_DEFAULT_ACTION
        )

    private val folderViewKey get() = "${viewTypeKey}_${PathSettingsKeys.suffixFor(Paths.get("/folder"))}"

    private fun assertReadInvalid(text: String) {
        val uri = Uri.parse("content://test.settings/enum-invalid")
        shadowOf(application.contentResolver)
            .registerInputStream(uri, ByteArrayInputStream(text.toByteArray()))
        try {
            SettingsTransfer.read(uri)
        } catch (e: SettingsTransfer.TransferException) {
            assertEquals(SettingsTransfer.TransferException.Kind.INVALID, e.kind)
            return
        }
        fail("Expected a TransferException of kind INVALID")
    }

    @Test
    fun anEnumSettingWithATextThatIsNoIntegerIsInvalid() {
        for ((resId, _) in enumSettings) {
            val text = settingsFile(mapOf(key(resId) to entry("string", "x")))
            assertReadInvalid(text)
            assertInvalidAndUnchanged(text)
        }
        val folderText = settingsFile(pathPreferences = mapOf(folderViewKey to entry("string", "x")))
        assertReadInvalid(folderText)
        assertInvalidAndUnchanged(folderText)
    }

    @Test
    fun anEnumSettingWithAnIntegerIsImportedAndTheSettingStillReads() {
        for (ordinal in listOf("1", "99")) {
            val preferences = enumSettings.associate { (resId, _) ->
                key(resId) to entry("string", ordinal)
            }
            val folder = mapOf(folderViewKey to entry("string", ordinal))

            SettingsTransfer.importFrom(settingsFile(preferences, folder))

            for ((resId, setting) in enumSettings) {
                assertEquals(ordinal, defaultSharedPreferences.getString(key(resId), null))
                assertNotNull(setting.valueCompat)
            }
            assertEquals(ordinal, pathPreferences.getString(folderViewKey, null))
            // An ordinal out of range is the default, no crash.
            val folderView = PathSettings.getFileListViewType(Paths.get("/folder")).valueCompat
            assertEquals(ordinal == "99", folderView == null)
        }
    }

    @Test
    fun settingsThatAreNoEnumKeepTheirTextAsItIs() {
        val preferences = listOf(
            R.string.pref_key_create_archive_type, R.string.pref_key_archive_file_name_encoding
        ).associate { key(it) to entry("string", "x") }

        SettingsTransfer.importFrom(settingsFile(preferences))

        for (key in preferences.keys) {
            assertEquals("x", defaultSharedPreferences.getString(key, null))
        }
    }

    @Test
    fun tooManyEntriesIsInvalid() {
        fun filler(count: Int) =
            (0 until count).associate { "key_filler_$it" to entry("boolean", true) }

        SettingsTransfer.importFrom(settingsFile(filler(1000)))

        assertInvalidAndUnchanged(settingsFile(filler(1001)))
        assertInvalidAndUnchanged(
            settingsFile(
                pathPreferences = (0..1000).associate {
                    "${viewTypeKey}_$it" to entry("string", "1")
                }
            )
        )
    }

    @Test
    fun aTooLongKeyIsInvalid() {
        assertInvalidAndUnchanged(
            settingsFile(mapOf("k".repeat(2049) to entry("boolean", true)))
        )
    }
}
