/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.Intent
import android.content.SharedPreferences
import android.os.Environment
import android.net.Uri
import android.os.Parcel
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.navigation.navigationItems
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.FtpServer
import me.zhanghai.android.files.storage.NfsServer
import me.zhanghai.android.files.storage.PrimaryStorageVolume
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.storage.Storages
import me.zhanghai.android.files.storage.StorageListJson
import me.zhanghai.android.files.storage.WebDavServer
import me.zhanghai.android.files.storage.hasSecret
import me.zhanghai.android.files.storage.isSecretMissing
import me.zhanghai.android.files.storage.withoutSecrets
import me.zhanghai.android.files.util.toBase64
import me.zhanghai.android.files.util.use
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Mode as FtpMode
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.nfs.client.Authority as NfsAuthority
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPasswordAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol

/**
 * Storage credentials (server passwords, SFTP private keys, the FTP server password) used to be
 * stored in plain text in the preferences and ended up in plain text in the settings export
 * (architecture review S-1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageCredentialsTest {
    /** AES-GCM with a fixed key, standing in for the Android Keystore, which is not on the JVM. */
    private class TestCipher : SecretCipher {
        var failDecryption = false
        var failEncryption = false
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
    private lateinit var secretsKey: String
    private lateinit var ftpServerPasswordKey: String

    // The instance the settings use: it is a lazy that keeps the first test's application.
    private val defaultSharedPreferences: SharedPreferences
        get() = me.zhanghai.android.files.app.defaultSharedPreferences

    private val smb = SmbServer(
        11L, "Files", SmbAuthority("smb.example.test", 445, "alice", "WORK"), SMB_PASSWORD, "share"
    )
    private val sftp = SftpServer(
        12L, null, SftpAuthority("sftp.example.test", 22, "bob"),
        PublicKeyAuthentication(PRIVATE_KEY, KEY_PASSPHRASE), ""
    )
    private val ftp = FtpServer(
        13L, null,
        FtpAuthority(FtpProtocol.FTPES, "ftp.example.test", 21, "carol", FtpMode.PASSIVE, "UTF-8"),
        FTP_PASSWORD, ""
    )
    private val webdav = WebDavServer(
        14L, null, WebDavAuthority(WebDavProtocol.DAVS, "dav.example.test", 443, "dave"),
        WebDavPasswordAuthentication(WEBDAV_PASSWORD), ""
    )
    private val nfs = NfsServer(15L, null, NfsAuthority("nfs.example.test", 2049, "/export", 1000, 100), "")
    private val storages: List<Storage> =
        listOf(FileSystemRoot(null, true), PrimaryStorageVolume(null, true), smb, sftp, ftp, webdav, nfs)

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        cipher.failEncryption = false
        cipher.failDecryption = false
        // Settings.STORAGES (production setting, may still listen from earlier test classes) keeps
        // EncryptedSecrets.default; point it at this class's cipher for every test.
        EncryptedSecrets.replaceDefaultForTesting(cipher)
        storagesKey = application.getString(R.string.pref_key_storages)
        secretsKey = StoragesSettingLiveData.secretsKey(storagesKey)
        ftpServerPasswordKey = application.getString(R.string.pref_key_ftp_server_password)
        defaultSharedPreferences.edit().clear().commit()
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    @After
    fun tearDown() {
        EncryptedSecrets.resetDefaultForTesting()
    }

    /** Everything stored in the default preferences, as one text. */
    private fun storedText(): String =
        defaultSharedPreferences.all.entries.joinToString("\n") { "${it.key}=${it.value}" }

    private fun assertNoSecrets(text: String) {
        for (secret in listOf(
            SMB_PASSWORD, PRIVATE_KEY, KEY_PASSPHRASE, FTP_PASSWORD, WEBDAV_PASSWORD,
            FTP_SERVER_PASSWORD
        )) {
            assertFalse("plain text secret in: $text", text.contains(secret))
            val base64 = android.util.Base64.encodeToString(
                secret.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
            )
            assertFalse("Base64 secret in: $text", text.contains(base64))
        }
    }

    private fun legacyParcel(storages: List<Storage>): String =
        Parcel.obtain().use { parcel ->
            parcel.writeValue(storages)
            parcel.marshall()
        }.toBase64().value

    private fun newStoragesSetting() = StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets)

    private fun describe(storages: List<Storage>): List<String> =
        storages.map { storage ->
            when (storage) {
                is SmbServer -> "smb ${storage.id} ${storage.customName} ${storage.authority} " +
                    "${storage.password} ${storage.relativePath}"
                is SftpServer -> "sftp ${storage.id} ${storage.authority} ${storage.authentication}"
                is FtpServer -> "ftp ${storage.id} ${storage.authority} ${storage.password}"
                is WebDavServer ->
                    "webdav ${storage.id} ${storage.authority} ${storage.authentication}"
                is NfsServer -> "nfs ${storage.id} ${storage.authority} ${storage.relativePath}"
                else -> "${storage.javaClass.simpleName} ${storage.customName}"
            }
        }

    @Test
    fun savedStoragesKeepNoCredentialInPlainText() {
        newStoragesSetting().putValue(storages)

        val stored = storedText()
        assertNoSecrets(stored)
        assertTrue(StorageListJson.isJson(defaultSharedPreferences.getString(storagesKey, null)!!))
        assertTrue(
            secrets.isEncrypted(defaultSharedPreferences.getString(secretsKey, null)!!)
        )
    }

    @Test
    fun savedStoragesLoadAgainWithTheirCredentials() {
        newStoragesSetting().putValue(storages)

        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun storagesOfAnEarlierVersionAreMigratedAndEncrypted() {
        defaultSharedPreferences.edit().putString(storagesKey, legacyParcel(storages)).commit()

        val loaded = newStoragesSetting().valueCompat

        assertEquals(describe(storages), describe(loaded))
        val stored = defaultSharedPreferences.getString(storagesKey, null)!!
        assertTrue(StorageListJson.isJson(stored))
        assertNoSecrets(storedText())
        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun migrationKeepsTheOldValueWhenEncryptionFails() {
        val legacy = legacyParcel(storages)
        // Before writing: settings created by earlier tests still listen for changes.
        cipher.failEncryption = true
        defaultSharedPreferences.edit().putString(storagesKey, legacy).commit()

        val loaded = newStoragesSetting().valueCompat

        assertEquals(describe(storages), describe(loaded))
        assertEquals(legacy, defaultSharedPreferences.getString(storagesKey, null))
    }

    /**
     * PrimaryStorageVolume.path threw a NullPointerException when the system listed no primary
     * storage volume. The navigation drawer listens to the storages for as long as the file list
     * is started, so saving the storages (which include the primary storage) crashed inside that
     * listener. This failed whenever a test that left a file list started ran before this class.
     */
    @Test
    fun savingStoragesWorksWhileTheNavigationDrawerObservesThemWithoutAPrimaryVolume() {
        Settings.STORAGES.putValue(listOf(FileSystemRoot(null, true)))
        val fileList = Robolectric.buildActivity(
            FileListActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), FileListActivity::class.java)
        ).create().start().postCreate(null)
        try {
            assertTrue(
                "Robolectric is expected to list no primary storage volume",
                StorageVolumeListLiveData.valueCompat.none { it.isPrimaryCompat }
            )

            newStoragesSetting().putValue(storages)
            // A second change must still reach the navigation drawer.
            Settings.STORAGES.putValue(storages)

            assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
            val primary = PrimaryStorageVolume(null, true)
            assertEquals(
                Paths.get(Environment.getExternalStorageDirectory().path), primary.path
            )
            // The drawer shows the name of every storage item.
            val items = navigationItems.filterNotNull()
            val titles = items.map { it.getTitle(application) }
            assertTrue(
                "primary storage missing in navigation drawer: $titles",
                primary.getName(application) in titles
            )
        } finally {
            fileList.pause().stop().destroy()
        }
    }

    @Test
    fun storagesStayWhenTheirCredentialsCannotBeDecrypted() {
        newStoragesSetting().putValue(storages)
        cipher.failDecryption = true

        val loaded = newStoragesSetting().valueCompat

        assertEquals(storages.map { it.id }, loaded.map { it.id })
        assertEquals(describe(storages.withoutSecrets()), describe(loaded))
        assertTrue(loaded.filter { it is SmbServer || it is SftpServer }.all { it.isSecretMissing })
    }


    private fun smbWithPassword(password: String) = SmbServer(
        11L, "Files", SmbAuthority("smb.example.test", 445, "alice", "WORK"), password, "share"
    )

    private val otherWebDav = WebDavServer(
        16L, null, WebDavAuthority(WebDavProtocol.DAVS, "dav2.example.test", 443, "erin"),
        WebDavPasswordAuthentication("webdav-secret-8"), ""
    )

    private fun storedSecretIds(): Set<Long> =
        StoragesSettingLiveData.decodeSecrets(
            secrets.decryptOrNull(defaultSharedPreferences.getString(secretsKey, null)!!)!!
        ).keys

    /** #526: a save while the stored credentials cannot be read must not destroy them. */
    @Test
    fun savingWhileCredentialsCannotBeDecryptedKeepsTheStoredCredentials() {
        newStoragesSetting().putValue(storages)
        val blob = defaultSharedPreferences.getString(secretsKey, null)
        cipher.failDecryption = true

        // Adding a server.
        val adding = newStoragesSetting()
        adding.putValue(adding.valueCompat + otherWebDav)
        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
        // Removing an entry.
        val removing = newStoragesSetting()
        removing.putValue(removing.valueCompat.filter { it.id != nfs.id })
        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
        // Changing the order.
        val moving = newStoragesSetting()
        moving.putValue(moving.valueCompat.reversed())
        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))

        cipher.failDecryption = false
        val expected: List<Storage> = (storages + otherWebDav).filter { it.id != nfs.id }.reversed()
        // The new server was saved without its credential, the others keep theirs.
        assertEquals(
            describe(expected.map { if (it.id == otherWebDav.id) listOf(it).withoutSecrets().single() else it }),
            describe(newStoragesSetting().valueCompat)
        )
    }

    /** #538: a change of only the credentials leaves the list as it was, so only they are stored. */
    @Test
    fun aPasswordChangedAloneIsSeenByTheSameSettingAtOnce() {
        val setting = newStoragesSetting()
        setting.putValue(storages)
        val changed = storages.map { if (it.id == smb.id) smbWithPassword("smb-secret-changed") else it }

        setting.putValue(changed)

        assertEquals(describe(changed), describe(setting.valueCompat))
    }

    @Test
    fun aPasswordChangedAloneSurvivesTheNextSaveOfTheList() {
        val setting = newStoragesSetting()
        setting.putValue(storages)
        val changed = storages.map { if (it.id == smb.id) smbWithPassword("smb-secret-changed") else it }
        setting.putValue(changed)

        // What Storages.addOrReplace does: build on the value in memory.
        setting.putValue(setting.valueCompat + otherWebDav)

        assertEquals(describe(changed + otherWebDav), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun storagesAddOrReplaceKeepsAPasswordChangedAlone() {
        Settings.STORAGES.putValue(emptyList())
        Storages.addOrReplace(smb)
        val changed = smbWithPassword("smb-secret-changed")

        Storages.addOrReplace(changed)
        Storages.addOrReplace(otherWebDav)

        assertEquals(
            describe(listOf(changed, otherWebDav)), describe(Settings.STORAGES.valueCompat)
        )
        assertEquals(
            describe(listOf(changed, otherWebDav)), describe(newStoragesSetting().valueCompat)
        )
    }

    @Test
    fun aSaveWithReadableSecretsStillWritesThem() {
        newStoragesSetting().putValue(storages)
        val changed = storages.map { if (it.id == smb.id) smbWithPassword("smb-secret-changed") else it }

        newStoragesSetting().putValue(changed)

        assertEquals(describe(changed), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun clearingAPasswordStillRemovesIt() {
        newStoragesSetting().putValue(storages)
        val cleared = storages.map { if (it.id == smb.id) smbWithPassword("") else it }

        newStoragesSetting().putValue(cleared)

        assertEquals(setOf(sftp.id, ftp.id, webdav.id), storedSecretIds())
        assertEquals(describe(cleared), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun placeholdersAreNotEncrypted() {
        newStoragesSetting().putValue(storages.withoutSecrets())

        assertNull(defaultSharedPreferences.getString(secretsKey, null))
    }

    @Test
    fun anUnreadableBlobIsNotRemovedWhenOnlyPlaceholdersRemain() {
        newStoragesSetting().putValue(storages)
        val blob = defaultSharedPreferences.getString(secretsKey, null)
        cipher.failDecryption = true

        val setting = newStoragesSetting()
        setting.putValue(setting.valueCompat.filter { !it.hasSecret })

        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
        cipher.failDecryption = false
        assertEquals(setOf(smb.id, sftp.id, ftp.id, webdav.id), storedSecretIds())
    }

    /** #537: the user can see that stored credentials cannot be read, and reset them. */
    @Test
    fun withoutAnyStoredCredentialsNothingIsUnreadable() {
        assertFalse(newStoragesSetting().hasUnreadableSecrets())
        newStoragesSetting().putValue(storages.withoutSecrets())
        cipher.failDecryption = true
        assertFalse(newStoragesSetting().hasUnreadableSecrets())
    }

    @Test
    fun readableStoredCredentialsAreNotUnreadable() {
        newStoragesSetting().putValue(storages)
        assertFalse(newStoragesSetting().hasUnreadableSecrets())
    }

    @Test
    fun storedCredentialsThatCannotBeDecryptedAreUnreadable() {
        newStoragesSetting().putValue(storages)
        cipher.failDecryption = true
        assertTrue(newStoragesSetting().hasUnreadableSecrets())
    }

    @Test
    fun resettingUnreadableCredentialsRemovesOnlyTheirBlobAndKeepsTheList() {
        newStoragesSetting().putValue(storages)
        val list = defaultSharedPreferences.getString(storagesKey, null)
        cipher.failDecryption = true

        val setting = newStoragesSetting()
        assertTrue(setting.resetSecrets())

        assertFalse(defaultSharedPreferences.contains(secretsKey))
        assertEquals(list, defaultSharedPreferences.getString(storagesKey, null))
        assertFalse(setting.hasUnreadableSecrets())
        val loaded = newStoragesSetting().valueCompat
        assertEquals(storages.map { it.id }, loaded.map { it.id })
        assertEquals(describe(storages.withoutSecrets()), describe(loaded))
        assertTrue(
            loaded.filter { it.hasSecret }.all { it.isSecretMissing }
        )
        assertEquals(setOf(smb.id, sftp.id, ftp.id, webdav.id), loaded.filter { it.hasSecret }.map { it.id }.toSet())
    }

    @Test
    fun resettingReadableCredentialsChangesNothing() {
        newStoragesSetting().putValue(storages)
        val blob = defaultSharedPreferences.getString(secretsKey, null)
        val list = defaultSharedPreferences.getString(storagesKey, null)

        assertFalse(newStoragesSetting().resetSecrets())

        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
        assertEquals(list, defaultSharedPreferences.getString(storagesKey, null))
        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun resettingWhenTheKeyIsBackSinceTheLookKeepsTheCredentials() {
        newStoragesSetting().putValue(storages)
        val blob = defaultSharedPreferences.getString(secretsKey, null)
        cipher.failDecryption = true
        val setting = newStoragesSetting()
        assertTrue(setting.hasUnreadableSecrets())

        cipher.failDecryption = false
        assertFalse(setting.resetSecrets())

        assertEquals(blob, defaultSharedPreferences.getString(secretsKey, null))
        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
    }

    @Test
    fun resettingWithoutAnyStoredCredentialsChangesNothing() {
        newStoragesSetting().putValue(storages.withoutSecrets())
        val before = storedText()

        assertFalse(newStoragesSetting().resetSecrets())

        assertEquals(before, storedText())
    }

    /** The dead end of #526 is gone: after the reset a new password is stored and read again. */
    @Test
    fun afterTheResetANewPasswordIsStoredAgain() {
        newStoragesSetting().putValue(storages)
        cipher.failDecryption = true
        newStoragesSetting().resetSecrets()
        cipher.failDecryption = false

        val setting = newStoragesSetting()
        val entered = smbWithPassword("entered-after-reset")
        setting.putValue(setting.valueCompat.map { if (it.id == entered.id) entered else it })

        assertEquals(
            "entered-after-reset",
            (newStoragesSetting().valueCompat.single { it.id == entered.id } as SmbServer).password
        )
        assertEquals(setOf(entered.id), storedSecretIds())
    }

    @Test
    fun ftpServerPasswordIsStoredEncrypted() {
        val setting = EncryptedStringSettingLiveData(
            R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty,
            secrets
        )

        setting.putValue(FTP_SERVER_PASSWORD)

        assertNoSecrets(storedText())
        assertEquals(
            FTP_SERVER_PASSWORD,
            EncryptedStringSettingLiveData(
                R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty,
                secrets
            ).valueCompat
        )
    }

    @Test
    fun plainFtpServerPasswordOfAnEarlierVersionIsEncryptedWhenRead() {
        defaultSharedPreferences.edit().putString(ftpServerPasswordKey, FTP_SERVER_PASSWORD).commit()

        val value = EncryptedStringSettingLiveData(
            R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty,
            secrets
        ).valueCompat

        assertEquals(FTP_SERVER_PASSWORD, value)
        assertNoSecrets(storedText())
    }

    private fun export(): String {
        val file = File(application.cacheDir, "export-test.json")
        SettingsTransfer.exportTo(Uri.fromFile(file), secrets)
        return file.readText()
    }

    @Test
    fun exportHasNoCredentialInPlainText() {
        newStoragesSetting().putValue(storages)
        EncryptedStringSettingLiveData(
            R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty,
            secrets
        ).putValue(FTP_SERVER_PASSWORD)

        val exported = export()

        assertNoSecrets(exported)
        assertFalse(exported.contains(secretsKey))
        assertFalse(File(application.cacheDir, "settings-export.json").exists())
    }

    @Test
    fun exportOfStoragesStillInTheOldFormatHasNoCredentialInPlainText() {
        defaultSharedPreferences.edit()
            .putString(storagesKey, legacyParcel(storages))
            .putString(ftpServerPasswordKey, FTP_SERVER_PASSWORD)
            .commit()

        assertNoSecrets(export())
    }

    @Test
    fun importOfAnExportWithoutCredentialsKeepsTheCredentialsOnThisDevice() {
        newStoragesSetting().putValue(storages)
        val exported = export()
        // Something else changes in between; the storages themselves are the same.
        defaultSharedPreferences.edit().putBoolean("key_other_test", true).commit()

        SettingsTransfer.importFrom(exported, secrets)

        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
        assertNoSecrets(storedText())
    }

    @Test
    fun importOfAnOldExportRestoresItsStorageCredentialsButNotTheFtpServerPassword() {
        EncryptedStringSettingLiveData(
            R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty,
            secrets
        ).putValue(DEVICE_FTP_SERVER_PASSWORD)
        val preferences = JSONObject()
            .put(storagesKey, JSONObject().put("t", "string").put("v", legacyParcel(storages)))
            .put(ftpServerPasswordKey, JSONObject().put("t", "string").put("v", FTP_SERVER_PASSWORD))
        val oldExport = JSONObject()
            .put("format", 1)
            .put("preferences", preferences)
            .put("pathPreferences", JSONObject())
            .put("sftpHostKeys", JSONObject.NULL)
            .toString()

        SettingsTransfer.importFrom(oldExport, secrets)

        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
        assertNoSecrets(storedText())
        // The built-in FTP server keeps the password of this device; a file cannot set it.
        assertEquals(
            DEVICE_FTP_SERVER_PASSWORD,
            EncryptedStringSettingLiveData(
                R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty,
                secrets
            ).valueCompat
        )
    }

    @Test
    fun importOnAnotherDeviceKeepsTheStoragesWithoutCredentials() {
        newStoragesSetting().putValue(storages)
        val exported = export()
        defaultSharedPreferences.edit().clear().commit()

        SettingsTransfer.importFrom(exported, secrets)

        val loaded = newStoragesSetting().valueCompat
        assertEquals(storages.map { it.id }, loaded.map { it.id })
        assertEquals(describe(storages.withoutSecrets()), describe(loaded))
    }

    @Test
    fun importWithoutStoragesKeepsTheStoragesAndTheirCredentials() {
        newStoragesSetting().putValue(storages)
        val export = JSONObject()
            .put("format", 1)
            .put("preferences", JSONObject())
            .put("pathPreferences", JSONObject())
            .put("sftpHostKeys", JSONObject.NULL)
            .toString()

        SettingsTransfer.importFrom(export, secrets)

        assertEquals(describe(storages), describe(newStoragesSetting().valueCompat))
    }

    companion object {
        // One cipher for all tests: a setting that an earlier test left listening for changes
        // keeps the EncryptedSecrets it was built with, and must see the failure that a test sets.
        private val cipher = TestCipher()
        private val secrets = EncryptedSecrets(cipher)

        private const val SMB_PASSWORD = "smb-secret-1"
        private const val PRIVATE_KEY = "PRIVATE-KEY-SECRET-2"
        private const val KEY_PASSPHRASE = "key-passphrase-3"
        private const val FTP_PASSWORD = "ftp-secret-4"
        private const val WEBDAV_PASSWORD = "webdav-secret-5"
        private const val FTP_SERVER_PASSWORD = "ftp-server-secret-6"
        private const val DEVICE_FTP_SERVER_PASSWORD = "device-ftp-server-secret-7"
    }
}
