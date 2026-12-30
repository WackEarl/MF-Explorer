/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import android.os.Parcel
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.storage.FtpServer
import me.zhanghai.android.files.storage.SftpServer
import me.zhanghai.android.files.storage.SmbServer
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageListJson
import me.zhanghai.android.files.storage.WebDavServer
import me.zhanghai.android.files.storage.isSecretMissing
import me.zhanghai.android.files.storage.secret
import me.zhanghai.android.files.storage.withoutSecrets
import me.zhanghai.android.files.util.toBase64
import me.zhanghai.android.files.util.use
import me.zhanghai.android.files.util.valueCompat
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Mode as FtpMode
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication as SftpPasswordAuthentication
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.webdav.client.AccessTokenAuthentication
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPasswordAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol

/**
 * An imported server keeps the credentials stored on this device only if it signs in the same way
 * as before. Every case loads the storages again after the import.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTransferCredentialsTest {
    /** AES-GCM with a fixed key, standing in for the Android Keystore, which is not on the JVM. */
    private class TestCipher : SecretCipher {
        var failDecryption = false
        private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

        override fun encrypt(plainText: ByteArray): ByteArray {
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

    // The instance the settings use: it is a lazy that keeps the first test's application.
    private val defaultSharedPreferences: SharedPreferences
        get() = me.zhanghai.android.files.app.defaultSharedPreferences

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        cipher.failDecryption = false
        EncryptedSecrets.replaceDefaultForTesting(cipher)
        storagesKey = application.getString(R.string.pref_key_storages)
        defaultSharedPreferences.edit().clear().commit()
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    @After
    fun tearDown() {
        EncryptedSecrets.resetDefaultForTesting()
    }

    private val smbAuthority = SmbAuthority("smb.example.test", 445, "alice", "WORK")
    private val sftpAuthority = SftpAuthority("sftp.example.test", 22, "bob")
    private val sftpKeyAuthority = SftpAuthority("key.example.test", 22, "ben")
    private val ftpAuthority = FtpAuthority(
        FtpProtocol.FTPES, "ftp.example.test", 21, "carol", FtpMode.PASSIVE, "UTF-8"
    )
    private val webDavAuthority =
        WebDavAuthority(WebDavProtocol.DAVS, "dav.example.test", 443, "dave")
    private val webDavTokenAuthority =
        WebDavAuthority(WebDavProtocol.DAVS, "token.example.test", 443, "erin")

    private fun smb(
        authority: SmbAuthority = smbAuthority,
        name: String? = "Files",
        path: String = "share"
    ) = SmbServer(SMB_ID, name, authority, "smb-secret", path)

    private fun sftp(
        authority: SftpAuthority = sftpAuthority,
        name: String? = null,
        path: String = ""
    ) = SftpServer(SFTP_ID, name, authority, SftpPasswordAuthentication("sftp-secret"), path)

    private fun sftpKey(
        authority: SftpAuthority = sftpKeyAuthority,
        name: String? = null,
        path: String = ""
    ) = SftpServer(
        SFTP_KEY_ID, name, authority, PublicKeyAuthentication("PRIVATE-KEY", "passphrase"), path
    )

    private fun ftp(
        authority: FtpAuthority = ftpAuthority,
        name: String? = null,
        path: String = "",
        id: Long = FTP_ID
    ) = FtpServer(id, name, authority, "ftp-secret", path)

    private fun webDav(
        authority: WebDavAuthority = webDavAuthority,
        name: String? = null,
        path: String = ""
    ) = WebDavServer(
        WEBDAV_ID, name, authority, WebDavPasswordAuthentication("webdav-secret"), path
    )

    private fun webDavToken(
        authority: WebDavAuthority = webDavTokenAuthority,
        name: String? = null,
        path: String = ""
    ) = WebDavServer(
        WEBDAV_TOKEN_ID, name, authority, AccessTokenAuthentication("access-token"), path
    )

    private val allServers: List<Storage>
        get() = listOf(smb(), sftp(), sftpKey(), ftp(), webDav(), webDavToken())

    private fun newStoragesSetting() =
        StoragesSettingLiveData(R.string.pref_key_storages, emptyList(), secrets)

    /** Makes [storages] the storages of this device, with nothing left from before. */
    private fun setDeviceStorages(storages: List<Storage>) {
        cipher.failDecryption = false
        defaultSharedPreferences.edit().clear().commit()
        newStoragesSetting().putValue(storages)
    }

    private fun import(storedStorages: String) {
        val preferences = JSONObject()
            .put(storagesKey, JSONObject().put("t", "string").put("v", storedStorages))
        val export = JSONObject()
            .put("format", 1)
            .put("preferences", preferences)
            .put("pathPreferences", JSONObject())
            .put("sftpHostKeys", JSONObject.NULL)
            .toString()
        SettingsTransfer.importFrom(export, secrets)
    }

    /** Imports [storages] as a current export does, without credentials. */
    private fun import(storages: List<Storage>) {
        import(StorageListJson.encode(storages.withoutSecrets()))
    }

    private fun loadStorages(): List<Storage> = newStoragesSetting().valueCompat

    /** Imports each of [changed] over [original] and checks that it gets no credentials. */
    private fun assertNoCredentials(original: Storage, vararg changed: Storage) {
        for (storage in changed) {
            setDeviceStorages(listOf(original))

            import(listOf(storage))

            val loaded = loadStorages().single()
            assertEquals(storage.javaClass, loaded.javaClass)
            assertEquals(storage.description, loaded.description)
            assertTrue("credentials for ${loaded.description}", loaded.isSecretMissing)
            assertNotEquals(original.id, loaded.id)
        }
    }

    private fun assertCredentialsKept(original: Storage, changed: Storage) {
        setDeviceStorages(listOf(original))

        import(listOf(changed))

        val loaded = loadStorages().single()
        assertEquals(original.id, loaded.id)
        assertEquals(original.secret, loaded.secret)
        assertEquals(changed.customName, loaded.customName)
    }

    @Test
    fun smbServerWithAnotherHost() {
        assertNoCredentials(smb(), smb(smbAuthority.copy(host = "other.example.test")))
    }

    @Test
    fun smbServerWithAnotherPortUserOrDomain() {
        assertNoCredentials(
            smb(),
            smb(smbAuthority.copy(port = 1445)),
            smb(smbAuthority.copy(username = "mallory")),
            smb(smbAuthority.copy(domain = "HOME")),
            smb(smbAuthority.copy(domain = null))
        )
    }

    @Test
    fun sftpServerWithPasswordAndAnotherAddress() {
        assertNoCredentials(
            sftp(),
            sftp(sftpAuthority.copy(host = "other.example.test")),
            sftp(sftpAuthority.copy(port = 2222)),
            sftp(sftpAuthority.copy(username = "mallory"))
        )
    }

    @Test
    fun sftpServerWithKeyAndAnotherAddress() {
        assertNoCredentials(
            sftpKey(),
            sftpKey(sftpKeyAuthority.copy(host = "other.example.test")),
            sftpKey(sftpKeyAuthority.copy(port = 2222)),
            sftpKey(sftpKeyAuthority.copy(username = "mallory"))
        )
    }

    @Test
    fun ftpServerWithAnotherAddressOrProtocol() {
        assertNoCredentials(
            ftp(),
            ftp(ftpAuthority.copy(host = "other.example.test")),
            ftp(ftpAuthority.copy(port = 2121)),
            ftp(ftpAuthority.copy(username = "mallory")),
            ftp(ftpAuthority.copy(protocol = FtpProtocol.FTP))
        )
    }

    @Test
    fun webDavServerWithPasswordAndAnotherAddressOrProtocol() {
        assertNoCredentials(
            webDav(),
            webDav(webDavAuthority.copy(host = "other.example.test")),
            webDav(webDavAuthority.copy(port = 8443)),
            webDav(webDavAuthority.copy(username = "mallory")),
            webDav(webDavAuthority.copy(protocol = WebDavProtocol.DAV))
        )
    }

    @Test
    fun webDavServerWithTokenAndAnotherAddressOrProtocol() {
        assertNoCredentials(
            webDavToken(),
            webDavToken(webDavTokenAuthority.copy(host = "other.example.test")),
            webDavToken(webDavTokenAuthority.copy(port = 8443)),
            webDavToken(webDavTokenAuthority.copy(username = "mallory")),
            webDavToken(webDavTokenAuthority.copy(protocol = WebDavProtocol.DAV))
        )
    }

    @Test
    fun anotherKindOfServerWithTheSameId() {
        assertNoCredentials(smb(), ftp(ftpAuthority.copy(host = "smb.example.test"), id = SMB_ID))
    }

    @Test
    fun smbServerWithAnotherNameAndPath() {
        assertCredentialsKept(smb(), smb(name = "Renamed", path = "other"))
    }

    @Test
    fun sftpServersWithAnotherNameAndPath() {
        assertCredentialsKept(sftp(), sftp(name = "Renamed", path = "other"))
        assertCredentialsKept(sftpKey(), sftpKey(name = "Renamed", path = "other"))
    }

    @Test
    fun ftpServerWithAnotherNamePathModeAndEncoding() {
        assertCredentialsKept(
            ftp(),
            ftp(
                ftpAuthority.copy(mode = FtpMode.ACTIVE, encoding = "ISO-8859-1"),
                name = "Renamed", path = "other"
            )
        )
    }

    @Test
    fun webDavServersWithAnotherNameAndPath() {
        assertCredentialsKept(webDav(), webDav(name = "Renamed", path = "other"))
        assertCredentialsKept(webDavToken(), webDavToken(name = "Renamed", path = "other"))
    }

    @Test
    fun twoServersWithTheSameIdInOneFile() {
        val real = smb()
        val other = smb(smbAuthority.copy(host = "other.example.test"))
        for (imported in listOf(listOf(real, other), listOf(other, real))) {
            setDeviceStorages(listOf(real))

            import(imported)

            val loaded = loadStorages()
            assertEquals(imported.map { it.description }, loaded.map { it.description })
            val loadedReal = loaded.single { it.description == real.description }
            val loadedOther = loaded.single { it.description == other.description }
            assertEquals(real.id, loadedReal.id)
            assertEquals(real.secret, loadedReal.secret)
            assertTrue(loadedOther.isSecretMissing)
            assertNotEquals(real.id, loadedOther.id)
        }
    }

    @Test
    fun twoServersWithTheSameIdOnADeviceWithoutThem() {
        val real = smb()
        val other = smb(smbAuthority.copy(host = "other.example.test"))
        for (imported in listOf(listOf(real, other), listOf(other, real))) {
            setDeviceStorages(emptyList())
            import(imported)
            val setting = newStoragesSetting()
            val entry = setting.valueCompat.single { it.description == real.description }
            val entered = SmbServer(entry.id, "Files", smbAuthority, "entered", "share")

            setting.putValue(setting.valueCompat.map { if (it.id == entry.id) entered else it })

            val loaded = loadStorages()
            assertEquals(imported.map { it.description }, loaded.map { it.description })
            assertEquals(2, loaded.map { it.id }.toSet().size)
            val loadedOther = loaded.single { it.description == other.description }
            assertTrue(loadedOther.isSecretMissing)
            val loadedReal = loaded.single { it.description == real.description }
            assertEquals(entered.secret, loadedReal.secret)
        }
    }

    @Test
    fun twoEqualServersWithTheSameIdOnADeviceWithoutThem() {
        setDeviceStorages(emptyList())

        import(listOf(smb(), smb()))

        assertEquals(2, loadStorages().map { it.id }.toSet().size)
    }

    @Test
    fun twoServersOfThisDeviceThatShareAnId() {
        val storages = listOf(smb(), smb(smbAuthority.copy(host = "other.example.test")))
        setDeviceStorages(storages)

        import(storages)

        val loaded = loadStorages()
        assertEquals(storages.map { it.description }, loaded.map { it.description })
        assertTrue(loaded.all { it.isSecretMissing })
        assertEquals(2, loaded.map { it.id }.toSet().size)
    }

    @Test
    fun unreadableCredentialsAndAnotherServerWithTheSameId() {
        setDeviceStorages(listOf(smb()))
        cipher.failDecryption = true

        import(listOf(smb(smbAuthority.copy(host = "other.example.test"))))

        cipher.failDecryption = false
        val loaded = loadStorages().single()
        assertTrue(loaded.isSecretMissing)
        assertNotEquals(SMB_ID, loaded.id)
    }

    @Test
    fun unreadableCredentialsAndTheIdOfARemovedServer() {
        setDeviceStorages(listOf(smb(), sftp()))
        cipher.failDecryption = true
        newStoragesSetting().putValue(listOf(smb()))

        import(listOf(sftp(sftpAuthority.copy(host = "other.example.test"))))

        cipher.failDecryption = false
        val loaded = loadStorages().single()
        assertTrue(loaded.isSecretMissing)
        assertNotEquals(SFTP_ID, loaded.id)
    }

    @Test
    fun unreadableCredentialsAndUnchangedServers() {
        setDeviceStorages(allServers)
        cipher.failDecryption = true

        import(allServers)

        cipher.failDecryption = false
        val loaded = loadStorages()
        assertEquals(allServers.map { it.id }, loaded.map { it.id })
        assertEquals(allServers.map { it.secret }, loaded.map { it.secret })
    }

    @Test
    fun oldExportWithItsOwnCredentialsAndAnotherHost() {
        setDeviceStorages(listOf(smb()))
        val imported: List<Storage> =
            listOf(
                SmbServer(
                    SMB_ID, "Files", smbAuthority.copy(host = "other.example.test"),
                    "password-of-the-file", "share"
                )
            )
        val parcel = Parcel.obtain().use { parcel ->
            parcel.writeValue(imported)
            parcel.marshall()
        }.toBase64().value

        import(parcel)

        val loaded = loadStorages().single() as SmbServer
        assertEquals("other.example.test", loaded.authority.host)
        assertEquals("password-of-the-file", loaded.password)
        assertNotEquals(SMB_ID, loaded.id)
    }

    companion object {
        private val cipher = TestCipher()

        // The default instance, not one of this class: a setting that a test left listening for
        // changes then uses the cipher of whichever test runs, including its failures.
        private val secrets = EncryptedSecrets.default

        private const val SMB_ID = 11L
        private const val SFTP_ID = 12L
        private const val SFTP_KEY_ID = 13L
        private const val FTP_ID = 14L
        private const val WEBDAV_ID = 15L
        private const val WEBDAV_TOKEN_ID = 16L
    }
}
