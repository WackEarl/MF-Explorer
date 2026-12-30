/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.ContentProvider
import android.content.ContentValues
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.sftp.client.HostKeys
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.StorageListJson
import me.zhanghai.android.files.storage.withoutSecrets
import me.zhanghai.android.files.util.valueCompat
import android.os.Parcel
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.filelist.OpenTabs
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.navigation.StandardDirectorySettings
import me.zhanghai.android.files.util.toBase64
import me.zhanghai.android.files.util.use
import org.junit.Assert.assertNull
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The error and boundary paths of [SettingsTransfer]: how the target file is opened, that an
 * import which cannot be prepared changes nothing, which files are rejected, and that an export
 * can be imported again (architecture review #217: B-3, B-10, S-7, T-3).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTransferErrorPathsTest {
    /** A file provider that records how the target is opened and hands out a real file. */
    class BackupProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            modes += mode
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?
        ): Int = 0

        companion object {
            val modes = mutableListOf<String>()
            lateinit var file: File
        }
    }

    /** AES-GCM with a fixed key, standing in for the Android Keystore, which is not on the JVM. */
    private class TestCipher : SecretCipher {
        var failEncryption = false
        var failDecryption = false
        private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

        override fun encrypt(plainText: ByteArray): ByteArray {
            check(!failEncryption) { "encryption failed" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(plainText)
        }

        override fun decrypt(cipherText: ByteArray): ByteArray {
            check(!failDecryption) { "decryption failed" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, cipherText, 0, 12))
            return cipher.doFinal(cipherText, 12, cipherText.size - 12)
        }
    }

    private lateinit var storagesKey: String
    private lateinit var backupUri: Uri

    // Not defaultSharedPreferences: that is a lazy that keeps the first test's application.
    // The instance the settings transfer uses.
    private val defaultSharedPreferences: SharedPreferences
        get() = me.zhanghai.android.files.app.defaultSharedPreferences

    // Keys of the per-folder view settings, the only ones an import takes for the folders, with a
    // hashed suffix like the app writes them (the import deletes other suffixes it cannot recover).
    private fun viewKey(folder: String) =
        application.getString(R.string.pref_key_file_list_view_type) + "_" +
            PathSettingsKeys.sha256Hex(folder)

    private val pathPreferences: SharedPreferences
        get() = application.getSharedPreferences(
            "${PreferenceManagerCompat.getDefaultSharedPreferencesName(application)}_path",
            PreferenceManagerCompat.defaultSharedPreferencesMode
        )

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        cipher.failEncryption = false
        cipher.failDecryption = false
        EncryptedSecrets.replaceDefaultForTesting(cipher)
        storagesKey = application.getString(R.string.pref_key_storages)
        defaultSharedPreferences.edit().clear().commit()
        pathPreferences.edit().clear().commit()
        HostKeys.replaceText(null)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        BackupProvider.modes.clear()
        BackupProvider.file = File.createTempFile("backup", ".json")
        Robolectric.buildContentProvider(BackupProvider::class.java).create(AUTHORITY)
        backupUri = Uri.parse("content://$AUTHORITY/backup")
    }

    @After
    fun tearDown() {
        EncryptedSecrets.resetDefaultForTesting()
        BackupProvider.file.delete()
    }

    private fun entry(type: String, value: Any): JSONObject =
        JSONObject().put("t", type).put("v", value)

    private fun settingsFile(
        preferences: Map<String, JSONObject> = emptyMap(),
        pathPreferences: Map<String, JSONObject> = emptyMap()
    ): JSONObject =
        JSONObject()
            .put("format", 1)
            .put("preferences", JSONObject(preferences))
            .put("pathPreferences", JSONObject(pathPreferences))
            .put("sftpHostKeys", JSONObject.NULL)

    private fun assertTransferException(kind: SettingsTransfer.TransferException.Kind, text: String) {
        try {
            SettingsTransfer.importFrom(text, secrets)
        } catch (e: SettingsTransfer.TransferException) {
            assertEquals(kind, e.kind)
            return
        }
        fail("Expected a TransferException of kind $kind")
    }

    private data class Snapshot(
        val defaultPreferences: Map<String, *>,
        val pathPreferences: Map<String, *>,
        val hostKeys: String?
    )

    private fun snapshot() =
        Snapshot(defaultSharedPreferences.all, pathPreferences.all, HostKeys.exportText())

    @Test
    fun exportOpensTheTargetForTruncatingWrite() {
        BackupProvider.file.writeBytes(ByteArray(1024 * 1024) { 'x'.code.toByte() })

        SettingsTransfer.exportTo(backupUri, secrets)

        assertEquals(listOf("wt"), BackupProvider.modes)
        val written = BackupProvider.file.readText()
        assertEquals(written.toByteArray().size.toLong(), BackupProvider.file.length())
        assertEquals(1, JSONObject(written).getInt("format"))
    }

    @Test
    fun importThatCannotEncryptSecretsChangesNothing() {
        val sftp = SftpServer(
            12L, null, SftpAuthority("sftp.example.test", 22, "bob"),
            PasswordAuthentication("secret-password"), ""
        )
        StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets).putValue(listOf(sftp))
        defaultSharedPreferences.edit().putBoolean("key_other_setting_test", true).commit()
        pathPreferences.edit().putString(viewKey("one"), "1").putString(viewKey("two"), "2").commit()
        HostKeys.replaceText("sftp.example.test\\:22=fingerprint\n")
        // The same storage without its password, as an export has it.
        val exported = settingsFile(
            preferences = mapOf(
                storagesKey to entry("string", StorageListJson.encode(listOf(sftp).withoutSecrets())),
                "key_other_setting_test" to entry("boolean", false)
            ),
            pathPreferences = mapOf(viewKey("three") to entry("string", "3"))
        ).toString()
        val before = snapshot()
        assertTrue(before.defaultPreferences.keys.any { it.startsWith(storagesKey) && it != storagesKey })
        cipher.failEncryption = true

        assertThrows(IOException::class.java) { SettingsTransfer.importFrom(exported, secrets) }

        assertEquals(before, snapshot())
        cipher.failEncryption = false
        assertEquals(
            PasswordAuthentication("secret-password"),
            (
                StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets)
                    .valueCompat.single() as SftpServer
            ).authentication
        )
    }

    /** #526: an import must not replace or remove stored credentials that cannot be read. */
    @Test
    fun importWithUnreadableStoredSecretsKeepsTheBlob() {
        val sftp = SftpServer(
            12L, null, SftpAuthority("sftp.example.test", 22, "bob"),
            PasswordAuthentication("secret-password"), ""
        )
        StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets).putValue(listOf(sftp))
        val secretsKey = StoragesSettingLiveData.secretsKey(storagesKey)
        val blob = defaultSharedPreferences.getString(secretsKey, null)
        val exported = settingsFile(
            preferences = mapOf(
                storagesKey to entry("string", StorageListJson.encode(listOf(sftp).withoutSecrets()))
            )
        ).toString()
        cipher.failDecryption = true

        SettingsTransfer.importFrom(exported, secrets)

        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
        cipher.failDecryption = false
        assertEquals(
            PasswordAuthentication("secret-password"),
            (
                StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets)
                    .valueCompat.single() as SftpServer
            ).authentication
        )
    }

    @Test
    fun importFromIsInvalidForNotJson() {
        assertTransferException(SettingsTransfer.TransferException.Kind.INVALID, "not json")
    }

    @Test
    fun importFromIsInvalidForAMissingFormat() {
        val file = settingsFile().apply { remove("format") }

        assertTransferException(SettingsTransfer.TransferException.Kind.INVALID, file.toString())
    }

    @Test
    fun importFromIsUnsupportedForFormat2() {
        val file = settingsFile().put("format", 2)

        assertTransferException(SettingsTransfer.TransferException.Kind.UNSUPPORTED, file.toString())
    }

    @Test
    fun importFromIsInvalidForAMissingSection() {
        val file = settingsFile().apply { remove("pathPreferences") }

        assertTransferException(SettingsTransfer.TransferException.Kind.INVALID, file.toString())
    }

    @Test
    fun importFromIsInvalidForAnEntryWithoutValidShape() {
        val file = settingsFile(preferences = mapOf("key_x_test" to entry("unknown", 1)))

        assertTransferException(SettingsTransfer.TransferException.Kind.INVALID, file.toString())
    }

    @Test
    fun readRejectsMoreThan8MiB() {
        val uri = Uri.parse("content://$AUTHORITY/too-big")
        shadowOf(application.contentResolver).registerInputStream(
            uri, ZeroInputStream(8 * 1024 * 1024 + 1)
        )

        try {
            SettingsTransfer.read(uri)
            fail("Expected a TransferException")
        } catch (e: SettingsTransfer.TransferException) {
            assertEquals(SettingsTransfer.TransferException.Kind.INVALID, e.kind)
        }
    }

    @Test
    fun exportThenImportKeepsPathPreferencesButNotTheSftpHostKeys() {
        val hostKeys = "sftp.example.test\\:22=fingerprint\n"
        val deviceHostKeys = "other.example.test\\:22=device-fingerprint\n"
        pathPreferences.edit().putString(viewKey("one"), "1").putString(viewKey("two"), "2").commit()
        HostKeys.replaceText(hostKeys)
        val pathBefore = pathPreferences.all
        SettingsTransfer.exportTo(backupUri, secrets)
        // The export still has the host keys, an import does not take them.
        assertEquals(hostKeys, JSONObject(BackupProvider.file.readText()).getString("sftpHostKeys"))
        pathPreferences.edit().clear().commit()
        HostKeys.replaceText(deviceHostKeys)

        SettingsTransfer.importFrom(SettingsTransfer.read(backupUri), secrets)

        assertEquals(pathBefore, pathPreferences.all)
        assertEquals(deviceHostKeys, HostKeys.exportText())
    }

    private fun storeFolderViews(count: Int) {
        val editor = pathPreferences.edit()
        for (index in 0 until count) {
            editor.putString(viewKey("folder-$index"), "1")
        }
        editor.commit()
    }

    private fun exportedPathKeys(): Set<String> {
        val section = JSONObject(BackupProvider.file.readText()).getJSONObject("pathPreferences")
        return section.keys().asSequence().toSet()
    }

    @Test
    fun exportCutsThePathPreferencesToTheImportLimitAndCanBeImported() {
        storeFolderViews(1200)

        val omitted = SettingsTransfer.exportTo(backupUri, secrets)

        assertEquals(200, omitted)
        assertEquals(1000, exportedPathKeys().size)
        SettingsTransfer.importFrom(SettingsTransfer.read(backupUri), secrets)
        assertEquals(1000, pathPreferences.all.size)
    }

    @Test
    fun exportOfExactlyTheLimitOmitsNothingAndOneMoreOmitsOne() {
        storeFolderViews(1000)

        assertEquals(0, SettingsTransfer.exportTo(backupUri, secrets))
        assertEquals(pathPreferences.all.keys, exportedPathKeys())

        storeFolderViews(1001)

        assertEquals(1, SettingsTransfer.exportTo(backupUri, secrets))
        assertEquals(1000, exportedPathKeys().size)
    }

    @Test
    fun exportKeepsTheSameFoldersEveryTime() {
        storeFolderViews(1200)
        SettingsTransfer.exportTo(backupUri, secrets)
        val first = exportedPathKeys()

        SettingsTransfer.exportTo(backupUri, secrets)

        assertEquals(first, exportedPathKeys())
        assertEquals(pathPreferences.all.keys.sorted().take(1000).toSet(), first)
    }

    private fun parcelString(value: Any): String =
        Parcel.obtain().use { parcel ->
            parcel.writeValue(value)
            parcel.marshall().toBase64().value
        }

    private fun storedStorageList(value: String) =
        settingsFile(
            preferences = mapOf(
                storagesKey to entry("string", value),
                "key_other_setting_test" to entry("boolean", false)
            )
        ).toString()

    private fun storeServerWithPassword() {
        val sftp = SftpServer(
            12L, null, SftpAuthority("sftp.example.test", 22, "bob"),
            PasswordAuthentication("secret-password"), ""
        )
        StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets)
            .putValue(listOf(sftp))
    }

    @Test
    fun importWithAnUnreadableStorageListChangesNothing() {
        storeServerWithPassword()
        pathPreferences.edit().putString(viewKey("one"), "1").commit()
        val before = snapshot()
        val unreadable = listOf(
            StorageListJson.PREFIX +
                "{\"version\":1,\"storages\":[{\"id\":\"1\",\"type\":\"futureType\"}]}",
            StorageListJson.PREFIX + "{\"version\":1,",
            StorageListJson.PREFIX + "{\"version\":2,\"storages\":[]}",
            "AAAA",
            "%%%",
            parcelString("not a list"),
            parcelString(listOf("not a storage"))
        )

        for (value in unreadable) {
            assertTransferException(
                SettingsTransfer.TransferException.Kind.INVALID, storedStorageList(value)
            )
            assertEquals(value, before, snapshot())
        }
    }

    private val parcelKeys: List<String>
        get() = listOf(
            R.string.pref_key_file_list_default_directory,
            R.string.pref_key_file_list_open_tabs,
            R.string.pref_key_file_list_sort_options,
            R.string.pref_key_standard_directory_settings,
            R.string.pref_key_bookmark_directories
        ).map { application.getString(it) }

    private fun assertParcelValueIsSkipped(key: String, value: String) {
        val deviceValue = parcelString("device value")
        defaultSharedPreferences.edit().clear()
            .putString(key, deviceValue)
            .putBoolean("key_other_setting_test", true)
            .commit()
        val restoreTabsKey = application.getString(R.string.pref_key_file_list_restore_tabs)
        val file = settingsFile(
            preferences = mapOf(
                key to entry("string", value),
                restoreTabsKey to entry("boolean", false)
            )
        )

        SettingsTransfer.importFrom(file.toString(), secrets)

        assertEquals(key, deviceValue, defaultSharedPreferences.getString(key, null))
        assertEquals(key, false, defaultSharedPreferences.all[restoreTabsKey])
    }

    @Test
    fun importSkipsAParcelValueOfAnotherTypeAndOneThatIsNotBase64() {
        for (key in parcelKeys) {
            assertParcelValueIsSkipped(key, parcelString("not the type"))
            assertParcelValueIsSkipped(key, "%%%")
        }
    }

    @Test
    fun importSkipsAListWithAWrongElement() {
        assertParcelValueIsSkipped(
            application.getString(R.string.pref_key_bookmark_directories),
            parcelString(listOf("x"))
        )
        assertParcelValueIsSkipped(
            application.getString(R.string.pref_key_standard_directory_settings),
            parcelString(listOf("x"))
        )
    }

    @Test
    fun aStoredParcelValueOfAnotherTypeGivesTheDefault() {
        val editor = defaultSharedPreferences.edit()
        for (key in parcelKeys) {
            editor.putString(key, parcelString("not the type"))
        }
        editor.putString(
            application.getString(R.string.pref_key_ftp_server_home_directory),
            parcelString("not the type")
        )
        editor.commit()
        val folder = Paths.get("/storage/emulated/0/sorted")
        pathPreferences.edit().putString(
            application.getString(R.string.pref_key_file_list_sort_options) + "_" +
                PathSettingsKeys.suffixFor(folder),
            parcelString("not the type")
        ).commit()

        val directory: Path = Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
        val home: Path = Settings.FTP_SERVER_HOME_DIRECTORY.valueCompat
        val tabs: OpenTabs? = Settings.FILE_LIST_OPEN_TABS.valueCompat
        val sortOptions: FileSortOptions = Settings.FILE_LIST_SORT_OPTIONS.valueCompat
        val standard: List<StandardDirectorySettings> =
            Settings.STANDARD_DIRECTORY_SETTINGS.valueCompat
        val bookmarks: List<BookmarkDirectory> = Settings.BOOKMARK_DIRECTORIES.valueCompat
        val folderSortOptions: FileSortOptions? =
            PathSettings.getFileListSortOptions(folder).value

        assertEquals(directory, home)
        assertNull(tabs)
        assertEquals(FileSortOptions.By.NAME, sortOptions.by)
        assertTrue(standard.isEmpty())
        assertTrue(bookmarks.all { it.path.toString().isNotEmpty() })
        assertNull(folderSortOptions)
    }

    @Test
    fun importSkipsFolderSortOptionsOfAnotherType() {
        val prefix = application.getString(R.string.pref_key_file_list_sort_options) + "_"
        val good = prefix + PathSettingsKeys.sha256Hex("good")
        val bad = prefix + PathSettingsKeys.sha256Hex("bad")
        val options = parcelString(
            FileSortOptions(FileSortOptions.By.SIZE, FileSortOptions.Order.DESCENDING, false)
        )
        val file = settingsFile(
            pathPreferences = mapOf(
                good to entry("string", options),
                bad to entry("string", parcelString("not the type"))
            )
        )

        SettingsTransfer.importFrom(file.toString(), secrets)

        assertEquals(mapOf(good to options), pathPreferences.all)
    }

    @Test
    fun importWithoutAStorageListKeepsAnUnreadableOneAndItsCredentials() {
        val list = StorageListJson.PREFIX + "{\"version\":2,\"storages\":[]}"
        val secretsKey = StoragesSettingLiveData.secretsKey(storagesKey)
        val blob = secrets.encrypt("{}")
        defaultSharedPreferences.edit().putString(storagesKey, list).putString(secretsKey, blob)
            .commit()
        val file = settingsFile(
            preferences = mapOf("key_other_setting_test" to entry("boolean", false))
        )

        SettingsTransfer.importFrom(file.toString(), secrets)

        assertEquals(list, defaultSharedPreferences.getString(storagesKey, null))
        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
    }

    @Test
    fun importOfAValidExportTakesEveryValue() {
        val values = mapOf(
            R.string.pref_key_file_list_default_directory to
                parcelString(Paths.get("/storage/emulated/0/Download")),
            R.string.pref_key_file_list_open_tabs to
                parcelString(OpenTabs(listOf(Paths.get("/storage")), 0)),
            R.string.pref_key_file_list_sort_options to parcelString(
                FileSortOptions(FileSortOptions.By.SIZE, FileSortOptions.Order.DESCENDING, false)
            ),
            R.string.pref_key_standard_directory_settings to
                parcelString(listOf(StandardDirectorySettings("Music", null, false))),
            R.string.pref_key_bookmark_directories to
                parcelString(listOf(BookmarkDirectory("Fotos", Paths.get("/storage")))),
            R.string.pref_key_storages to StorageListJson.encode(emptyList())
        ).mapKeys { application.getString(it.key) }
        storeServerWithPassword()
        val file = settingsFile(preferences = values.mapValues { entry("string", it.value) })

        SettingsTransfer.importFrom(file.toString(), secrets)

        assertEquals(values, defaultSharedPreferences.all)
    }

    /** A stream of [remaining] zero bytes. */
    private class ZeroInputStream(private var remaining: Int) : InputStream() {
        override fun read(): Int =
            if (remaining > 0) {
                remaining--
                0
            } else {
                -1
            }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0) {
                return -1
            }
            val count = minOf(length, remaining)
            buffer.fill(0, offset, offset + count)
            remaining -= count
            return count
        }
    }

    private companion object {
        // One cipher for all tests. A setting that an earlier test left listening for changes keeps
        // the EncryptedSecrets it was built with, so the tests use the default one, whose cipher
        // setUp replaces (see StorageCredentialsTest), not an instance of their own.
        val cipher = TestCipher()
        val secrets = EncryptedSecrets.default

        const val AUTHORITY = "test.settings"
    }
}
