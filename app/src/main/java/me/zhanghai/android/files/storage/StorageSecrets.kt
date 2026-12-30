/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication as SftpPasswordAuthentication
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication
import me.zhanghai.android.files.provider.webdav.client.AccessTokenAuthentication
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPasswordAuthentication
import org.json.JSONObject
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority

/**
 * The credentials of a storage: SMB, SFTP, FTP and WebDAV passwords, SFTP private keys and their
 * passphrases, and WebDAV access tokens. They are kept apart from the storage list so that they
 * can be stored encrypted and left out of a settings export.
 */
sealed class StorageSecret {
    data class Password(val password: String) : StorageSecret()

    data class PrivateKey(val privateKey: String, val passphrase: String?) : StorageSecret()

    data class AccessToken(val accessToken: String) : StorageSecret()

    fun toJson(): JSONObject =
        when (this) {
            is Password -> JSONObject().put(KEY_TYPE, TYPE_PASSWORD).put(KEY_PASSWORD, password)
            is PrivateKey -> JSONObject().put(KEY_TYPE, TYPE_PRIVATE_KEY)
                .put(KEY_PRIVATE_KEY, privateKey)
                .put(KEY_PASSPHRASE, passphrase ?: JSONObject.NULL)
            is AccessToken -> JSONObject().put(KEY_TYPE, TYPE_ACCESS_TOKEN)
                .put(KEY_ACCESS_TOKEN, accessToken)
        }

    companion object {
        private const val KEY_TYPE = "type"
        private const val KEY_PASSWORD = "password"
        private const val KEY_PRIVATE_KEY = "privateKey"
        private const val KEY_PASSPHRASE = "passphrase"
        private const val KEY_ACCESS_TOKEN = "accessToken"
        private const val TYPE_PASSWORD = "password"
        private const val TYPE_PRIVATE_KEY = "privateKey"
        private const val TYPE_ACCESS_TOKEN = "accessToken"

        fun fromJson(json: JSONObject): StorageSecret? =
            when (json.getString(KEY_TYPE)) {
                TYPE_PASSWORD -> Password(json.getString(KEY_PASSWORD))
                TYPE_PRIVATE_KEY -> PrivateKey(
                    json.getString(KEY_PRIVATE_KEY),
                    if (json.isNull(KEY_PASSPHRASE)) null else json.getString(KEY_PASSPHRASE)
                )
                TYPE_ACCESS_TOKEN -> AccessToken(json.getString(KEY_ACCESS_TOKEN))
                else -> null
            }
    }
}

/** The credentials of storages, keyed by [Storage.id]. */
typealias StorageSecrets = Map<Long, StorageSecret>

/** Whether this storage signs in with a credential that has to be stored. */
val Storage.hasSecret: Boolean
    get() = when (this) {
        is SmbServer, is FtpServer, is SftpServer -> true
        is WebDavServer -> authentication !is NoneAuthentication
        else -> false
    }

val Storage.secret: StorageSecret?
    get() = when (this) {
        is SmbServer -> StorageSecret.Password(password)
        is FtpServer -> StorageSecret.Password(password)
        is SftpServer -> when (val authentication = authentication) {
            is SftpPasswordAuthentication -> StorageSecret.Password(authentication.password)
            is PublicKeyAuthentication -> StorageSecret.PrivateKey(
                authentication.privateKey, authentication.privateKeyPassword
            )
        }
        is WebDavServer -> when (val authentication = authentication) {
            is WebDavPasswordAuthentication -> StorageSecret.Password(authentication.password)
            is AccessTokenAuthentication -> StorageSecret.AccessToken(authentication.accessToken)
            is NoneAuthentication -> null
        }
        else -> null
    }

/** Whether this storage signs in with a credential that is missing, e.g. after an import. */
val Storage.isSecretMissing: Boolean
    get() = hasSecret && when (val secret = secret) {
        is StorageSecret.Password -> secret.password.isEmpty()
        is StorageSecret.PrivateKey -> secret.privateKey.isEmpty()
        is StorageSecret.AccessToken -> secret.accessToken.isEmpty()
        null -> true
    }

/** This storage without its credential. */
fun Storage.withoutSecret(): Storage =
    when (this) {
        is SmbServer -> SmbServer(id, customName, authority, "", relativePath)
        is FtpServer -> FtpServer(id, customName, authority, "", relativePath)
        is SftpServer -> SftpServer(
            id, customName, authority,
            when (authentication) {
                is SftpPasswordAuthentication -> SftpPasswordAuthentication("")
                is PublicKeyAuthentication -> PublicKeyAuthentication("", null)
            },
            relativePath
        )
        is WebDavServer -> WebDavServer(
            id, customName, authority,
            when (authentication) {
                is WebDavPasswordAuthentication -> WebDavPasswordAuthentication("")
                is AccessTokenAuthentication -> AccessTokenAuthentication("")
                is NoneAuthentication -> authentication
            },
            relativePath
        )
        else -> this
    }

/**
 * This storage with [secret] as its credential. A secret of another kind than the storage signs in
 * with is ignored, and so is a secret for a storage that has none.
 */
fun Storage.withSecret(secret: StorageSecret?): Storage {
    if (secret == null) {
        return this
    }
    return when (this) {
        is SmbServer ->
            if (secret is StorageSecret.Password) {
                SmbServer(id, customName, authority, secret.password, relativePath)
            } else {
                this
            }
        is FtpServer ->
            if (secret is StorageSecret.Password) {
                FtpServer(id, customName, authority, secret.password, relativePath)
            } else {
                this
            }
        is SftpServer ->
            when {
                authentication is SftpPasswordAuthentication && secret is StorageSecret.Password ->
                    SftpServer(
                        id, customName, authority, SftpPasswordAuthentication(secret.password),
                        relativePath
                    )
                authentication is PublicKeyAuthentication && secret is StorageSecret.PrivateKey ->
                    SftpServer(
                        id, customName, authority,
                        PublicKeyAuthentication(secret.privateKey, secret.passphrase), relativePath
                    )
                else -> this
            }
        is WebDavServer ->
            when {
                authentication is WebDavPasswordAuthentication &&
                    secret is StorageSecret.Password ->
                    WebDavServer(
                        id, customName, authority, WebDavPasswordAuthentication(secret.password),
                        relativePath
                    )
                authentication is AccessTokenAuthentication &&
                    secret is StorageSecret.AccessToken ->
                    WebDavServer(
                        id, customName, authority, AccessTokenAuthentication(secret.accessToken),
                        relativePath
                    )
                else -> this
            }
        else -> this
    }
}

/**
 * What has to be equal for two servers to sign in the same way: the kind of server, protocol, host,
 * port, user name and domain. `null` for a storage that is not such a server. Compared exactly.
 */
internal val Storage.signInTarget: Any?
    get() = when (this) {
        is SmbServer -> authority
        is SftpServer -> authority
        is WebDavServer -> authority
        // The mode and the encoding do not change who the server signs in to.
        is FtpServer -> authority.copy(
            mode = FtpAuthority.DEFAULT_MODE, encoding = FtpAuthority.DEFAULT_ENCODING
        )
        else -> null
    }

/** A copy of this server with a new id; any other storage is returned unchanged. */
internal fun Storage.withNewId(): Storage =
    when (this) {
        is SmbServer -> SmbServer(null, customName, authority, password, relativePath)
        is FtpServer -> FtpServer(null, customName, authority, password, relativePath)
        is SftpServer -> SftpServer(null, customName, authority, authentication, relativePath)
        is WebDavServer -> WebDavServer(null, customName, authority, authentication, relativePath)
        else -> this
    }

fun List<Storage>.collectSecrets(): StorageSecrets =
    mapNotNull { storage -> storage.secret?.let { storage.id to it } }.toMap()

fun List<Storage>.withoutSecrets(): List<Storage> = map { it.withoutSecret() }

fun List<Storage>.withSecrets(secrets: StorageSecrets): List<Storage> =
    map { it.withSecret(secrets[it.id]) }
