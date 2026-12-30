/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.net.Uri
import android.os.Parcel
import me.zhanghai.android.files.app.appClassLoader
import me.zhanghai.android.files.file.asDocumentTreeUri
import me.zhanghai.android.files.file.asExternalStorageUri
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication as SftpPasswordAuthentication
import me.zhanghai.android.files.provider.sftp.client.PublicKeyAuthentication
import me.zhanghai.android.files.provider.webdav.client.AccessTokenAuthentication
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPasswordAuthentication
import me.zhanghai.android.files.util.asBase64
import me.zhanghai.android.files.util.toByteArray
import me.zhanghai.android.files.util.use
import org.json.JSONArray
import org.json.JSONObject
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Mode as FtpMode
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.nfs.client.Authority as NfsAuthority
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol

/**
 * The storage list as JSON. Unlike the Parcel format that earlier versions stored, JSON keeps its
 * meaning across Android versions and changes to the storage classes. Credentials are never part
 * of it; see [StorageSecret].
 */
object StorageListJson {
    /** Stored values start with this, which Base64 (the old Parcel format) never contains. */
    const val PREFIX = "mf-storages-json:"

    private const val VERSION = 1

    fun isJson(stored: String): Boolean = stored.startsWith(PREFIX)

    fun encode(storages: List<Storage>): String {
        val array = JSONArray()
        for (storage in storages) {
            array.put(encodeStorage(storage))
        }
        return PREFIX + JSONObject().put("version", VERSION).put("storages", array).toString()
    }

    /** @throws Exception if [stored] is not a storage list in this format. */
    fun decode(stored: String): List<Storage> {
        require(isJson(stored)) { "Not a JSON storage list" }
        val json = JSONObject(stored.substring(PREFIX.length))
        val version = json.getInt("version")
        require(version <= VERSION) { "Unsupported storage list version $version" }
        val array = json.getJSONArray("storages")
        return (0 until array.length()).map { decodeStorage(array.getJSONObject(it)) }
    }

    /**
     * Reads the Parcel format that versions before the JSON format stored.
     *
     * @throws Exception if [stored] is not a storage list in that format.
     */
    fun decodeLegacyParcel(stored: String): List<Storage> {
        val bytes = stored.asBase64().toByteArray()
        return Parcel.obtain().use { parcel ->
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            val value = parcel.readValue(appClassLoader)
            require(value is List<*> && value.all { it is Storage }) { "Not a storage list" }
            @Suppress("UNCHECKED_CAST")
            value as List<Storage>
        }
    }

    private fun encodeStorage(storage: Storage): JSONObject {
        val json = JSONObject().put("id", storage.id.toString())
            .put("customName", storage.customName ?: JSONObject.NULL)
        when (storage) {
            is FileSystemRoot -> json.put("type", "fileSystemRoot")
                .put("isVisible", storage.isVisible)
            is PrimaryStorageVolume -> json.put("type", "primaryStorageVolume")
                .put("isVisible", storage.isVisible)
            is DocumentTree -> json.put("type", "documentTree")
                .put("uri", storage.uri.value.toString())
            is ExternalStorageShortcut -> json.put("type", "externalStorageShortcut")
                .put("uri", storage.uri.value.toString())
            is SmbServer -> json.put("type", "smb")
                .put("host", storage.authority.host)
                .put("port", storage.authority.port)
                .put("username", storage.authority.username)
                .put("domain", storage.authority.domain ?: JSONObject.NULL)
                .put("relativePath", storage.relativePath)
            is SftpServer -> json.put("type", "sftp")
                .put("host", storage.authority.host)
                .put("port", storage.authority.port)
                .put("username", storage.authority.username)
                .put(
                    "authentication",
                    when (storage.authentication) {
                        is SftpPasswordAuthentication -> "password"
                        is PublicKeyAuthentication -> "publicKey"
                    }
                )
                .put("relativePath", storage.relativePath)
            is FtpServer -> json.put("type", "ftp")
                .put("protocol", storage.authority.protocol.name)
                .put("host", storage.authority.host)
                .put("port", storage.authority.port)
                .put("username", storage.authority.username)
                .put("mode", storage.authority.mode.name)
                .put("encoding", storage.authority.encoding)
                .put("relativePath", storage.relativePath)
            is WebDavServer -> json.put("type", "webdav")
                .put("protocol", storage.authority.protocol.name)
                .put("host", storage.authority.host)
                .put("port", storage.authority.port)
                .put("username", storage.authority.username)
                .put(
                    "authentication",
                    when (storage.authentication) {
                        is NoneAuthentication -> "none"
                        is WebDavPasswordAuthentication -> "password"
                        is AccessTokenAuthentication -> "accessToken"
                    }
                )
                .put("relativePath", storage.relativePath)
            is NfsServer -> json.put("type", "nfs")
                .put("host", storage.authority.host)
                .put("nfsPort", storage.authority.nfsPort)
                .put("export", storage.authority.export)
                .put("uid", storage.authority.uid)
                .put("gid", storage.authority.gid)
                .put("relativePath", storage.relativePath)
            else -> throw IllegalArgumentException("Unknown storage ${storage.javaClass.name}")
        }
        return json
    }

    private fun decodeStorage(json: JSONObject): Storage {
        val id = json.getString("id").toLong()
        val customName = if (json.isNull("customName")) null else json.getString("customName")
        return when (val type = json.getString("type")) {
            "fileSystemRoot" -> FileSystemRoot(customName, json.getBoolean("isVisible"))
            "primaryStorageVolume" -> PrimaryStorageVolume(customName, json.getBoolean("isVisible"))
            "documentTree" -> DocumentTree(
                id, customName, Uri.parse(json.getString("uri")).asDocumentTreeUri()
            )
            "externalStorageShortcut" -> ExternalStorageShortcut(
                id, customName, Uri.parse(json.getString("uri")).asExternalStorageUri()
            )
            "smb" -> SmbServer(
                id, customName,
                SmbAuthority(
                    json.getString("host"), json.getInt("port"), json.getString("username"),
                    if (json.isNull("domain")) null else json.getString("domain")
                ),
                "", json.getString("relativePath")
            )
            "sftp" -> SftpServer(
                id, customName,
                SftpAuthority(json.getString("host"), json.getInt("port"), json.getString("username")),
                when (val authentication = json.getString("authentication")) {
                    "password" -> SftpPasswordAuthentication("")
                    "publicKey" -> PublicKeyAuthentication("", null)
                    else -> throw IllegalArgumentException(
                        "Unknown SFTP authentication $authentication"
                    )
                },
                json.getString("relativePath")
            )
            "ftp" -> FtpServer(
                id, customName,
                FtpAuthority(
                    FtpProtocol.valueOf(json.getString("protocol")), json.getString("host"),
                    json.getInt("port"), json.getString("username"),
                    FtpMode.valueOf(json.getString("mode")), json.getString("encoding")
                ),
                "", json.getString("relativePath")
            )
            "webdav" -> WebDavServer(
                id, customName,
                WebDavAuthority(
                    WebDavProtocol.valueOf(json.getString("protocol")), json.getString("host"),
                    json.getInt("port"), json.getString("username")
                ),
                when (val authentication = json.getString("authentication")) {
                    "none" -> NoneAuthentication
                    "password" -> WebDavPasswordAuthentication("")
                    "accessToken" -> AccessTokenAuthentication("")
                    else -> throw IllegalArgumentException(
                        "Unknown WebDAV authentication $authentication"
                    )
                },
                json.getString("relativePath")
            )
            "nfs" -> NfsServer(
                id, customName,
                NfsAuthority(
                    json.getString("host"), json.getInt("nfsPort"), json.getString("export"),
                    json.getInt("uid"), json.getInt("gid")
                ),
                json.getString("relativePath")
            )
            else -> throw IllegalArgumentException("Unknown storage type $type")
        }
    }
}
