/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import android.net.Uri
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.app.migratePathSettingsKeys
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageListJson
import me.zhanghai.android.files.storage.collectSecrets
import me.zhanghai.android.files.storage.isSecretMissing
import me.zhanghai.android.files.storage.withSecret
import me.zhanghai.android.files.storage.withSecrets
import me.zhanghai.android.files.storage.withoutSecrets
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.provider.sftp.client.HostKeys
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

private const val LOG_TAG = "SettingsTransfer"

object SettingsTransfer {
    private const val FORMAT = 1
    private const val MAX_BYTES = 8 * 1024 * 1024

    fun exportTo(uri: Uri) {
        val json = JSONObject()
            .put("format", FORMAT)
            .put("preferences", encodePreferences(exportablePreferences()))
            .put("pathPreferences", encodePreferences(pathPreferences().all))
            .put("sftpHostKeys", HostKeys.exportText() ?: JSONObject.NULL)
        // Written straight to the chosen file, without a temporary copy in the cache. Mode "wt":
        // the default "w" does not truncate on every provider since Android 10, so a longer
        // earlier file would leave its tail behind the new JSON.
        application.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            output.write(json.toString().toByteArray(Charsets.UTF_8))
        } ?: throw IOException("Could not open the settings file")
    }

    fun read(uri: Uri): String {
        val text = application.contentResolver.openInputStream(uri)?.use { input ->
            String(input.readAtMost(MAX_BYTES), Charsets.UTF_8)
        } ?: throw IOException("Could not open the settings file")
        validate(text)
        return text
    }

    fun importFrom(text: String) {
        val json = validate(text)
        val preferences = defaultPreferences()
        val storagesKey = application.getString(R.string.pref_key_storages)
        val ftpServerPasswordKey = application.getString(R.string.pref_key_ftp_server_password)
        // Exports do not contain credentials, so remember the current ones for storages that the
        // imported file also has.
        val previousStorages = readStorages(preferences, storagesKey)
        putAll(
            preferences, decodePreferences(json.getJSONObject("preferences")),
            keepIfMissing = keysKeptIfMissing() + storagesKey +
                StoragesSettingLiveData.secretsKey(storagesKey) + ftpServerPasswordKey
        )
        restoreCredentials(preferences, storagesKey, previousStorages)
        restoreFtpServerPassword(preferences, ftpServerPasswordKey)
        putAll(pathPreferences(), decodePreferences(json.getJSONObject("pathPreferences")))
        // A file exported from 2.1.7 still has plaintext path suffixes.
        migratePathSettingsKeys()
        HostKeys.replaceText(
            if (json.isNull("sftpHostKeys")) null else json.getString("sftpHostKeys")
        )
    }

    private fun validate(text: String): JSONObject {
        val json = parse(text)
        try {
            decodePreferences(json.getJSONObject("preferences"))
            decodePreferences(json.getJSONObject("pathPreferences"))
            if (!json.isNull("sftpHostKeys")) {
                json.getString("sftpHostKeys")
            }
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            throw TransferException(TransferException.Kind.INVALID)
        }
        return json
    }

    private fun parse(text: String): JSONObject {
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw TransferException(TransferException.Kind.INVALID)
        }
        val format = try {
            json.getInt("format")
        } catch (e: JSONException) {
            throw TransferException(TransferException.Kind.INVALID)
        }
        if (format > FORMAT) {
            throw TransferException(TransferException.Kind.UNSUPPORTED)
        }
        if (format != FORMAT || !json.has("preferences") || !json.has("pathPreferences")
            || !json.has("sftpHostKeys")
        ) {
            throw TransferException(TransferException.Kind.INVALID)
        }
        return json
    }

    private fun encodePreferences(preferences: Map<String, *>): JSONObject {
        val encoded = JSONObject()
        for ((key, value) in preferences) {
            if (value != null) {
                encoded.put(key, encodeValue(value))
            }
        }
        return encoded
    }

    private fun encodeValue(value: Any): JSONObject {
        val encoded = JSONObject()
        when (value) {
            is String -> {
                encoded.put("t", "string")
                encoded.put("v", value)
            }
            is Set<*> -> {
                encoded.put("t", "stringSet")
                encoded.put("v", org.json.JSONArray(value.map { it as String }))
            }
            is Int -> {
                encoded.put("t", "int")
                encoded.put("v", value)
            }
            is Long -> {
                encoded.put("t", "long")
                encoded.put("v", value.toString())
            }
            is Float -> {
                encoded.put("t", "float")
                encoded.put("v", value.toString())
            }
            is Boolean -> {
                encoded.put("t", "boolean")
                encoded.put("v", value)
            }
            else -> throw IllegalStateException("Cannot export ${value.javaClass.name}")
        }
        return encoded
    }

    private fun decodePreferences(encoded: JSONObject): Map<String, Any> {
        val values = LinkedHashMap<String, Any>(encoded.length())
        val keys = encoded.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = try {
                encoded.getJSONObject(key)
            } catch (e: JSONException) {
                throw TransferException(TransferException.Kind.INVALID)
            }
            values[key] = decodeValue(entry)
        }
        return values
    }

    private fun decodeValue(entry: JSONObject): Any =
        try {
            when (entry.getString("t")) {
                "string" -> entry.getString("v")
                "stringSet" -> {
                    val array = entry.getJSONArray("v")
                    val values = LinkedHashSet<String>(array.length())
                    for (index in 0 until array.length()) {
                        values.add(array.getString(index))
                    }
                    values
                }
                "int" -> entry.getInt("v")
                "long" -> entry.getString("v").toLong()
                "float" -> entry.getString("v").toFloat()
                "boolean" -> entry.getBoolean("v")
                else -> throw TransferException(TransferException.Kind.INVALID)
            }
        } catch (e: TransferException) {
            throw e
        } catch (e: Exception) {
            throw TransferException(TransferException.Kind.INVALID)
        }

    /**
     * Every setting of the default preferences. An export only has the settings that were stored
     * when it was made, so a file from an older version lacks settings added since, and a setting
     * that still has its default may not be stored at all. Importing must not turn such a setting
     * back to its default, so a setting the file lacks keeps its current value unless the file
     * has one.
     */
    private fun keysKeptIfMissing(): Set<String> = defaultPreferences().all.keys

    /**
     * Replaces all [preferences] with [values]. A key of [keepIfMissing] that [values] lacks keeps
     * its current value.
     */
    internal fun putAll(
        preferences: SharedPreferences,
        values: Map<String, Any>,
        keepIfMissing: Set<String> = emptySet()
    ) {
        val kept = LinkedHashMap<String, Any>()
        for (key in keepIfMissing) {
            if (key !in values) {
                preferences.all[key]?.let { kept[key] = it }
            }
        }
        val editor = preferences.edit()
        editor.clear()
        putValues(editor, kept)
        putValues(editor, values)
        if (!editor.commit()) {
            throw IOException("Could not store settings")
        }
    }

    private fun putValues(editor: SharedPreferences.Editor, values: Map<String, Any>) {
        for ((key, value) in values) {
            when (value) {
                is String -> editor.putString(key, value)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    editor.putStringSet(key, value as Set<String>)
                }
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is Boolean -> editor.putBoolean(key, value)
                else -> throw TransferException(TransferException.Kind.INVALID)
            }
        }
    }

    /**
     * The default preferences without credentials: the storages are exported without their
     * passwords, private keys and tokens, their encrypted secrets are left out, and so is the
     * password of the built-in FTP server. A storage list still in the old format is exported
     * as JSON without credentials too.
     */
    private fun exportablePreferences(): Map<String, *> {
        val preferences = defaultPreferences()
        val storagesKey = application.getString(R.string.pref_key_storages)
        val ftpServerPasswordKey = application.getString(R.string.pref_key_ftp_server_password)
        val values = LinkedHashMap<String, Any?>(preferences.all)
        values.remove(StoragesSettingLiveData.secretsKey(storagesKey))
        values.remove(ftpServerPasswordKey)
        val stored = preferences.getString(storagesKey, null)
        if (stored != null) {
            values[storagesKey] = StorageListJson.encode(readStorages(preferences, storagesKey).withoutSecrets())
        }
        return values
    }

    private fun readStorages(preferences: SharedPreferences, key: String): List<Storage> {
        val stored = preferences.getString(key, null) ?: return emptyList()
        return try {
            if (StorageListJson.isJson(stored)) {
                val secrets = preferences.getString(StoragesSettingLiveData.secretsKey(key), null)
                    ?.let { EncryptedSecrets.decryptOrNull(it) }
                    ?.let { StoragesSettingLiveData.decodeSecrets(it) }
                    .orEmpty()
                StorageListJson.decode(stored).withSecrets(secrets)
            } else {
                StorageListJson.decodeLegacyParcel(stored)
            }
        } catch (e: Exception) {
            e.logFailure(LOG_TAG, "Cannot read the stored storages")
            emptyList()
        }
    }

    /**
     * Stores the imported storages in the current format. A storage from an older export brings
     * its credentials with it; a storage without credentials gets the credentials it had on this
     * device before the import, if it was there. Any other storage stays without credentials,
     * and the user enters them again in its edit screen.
     */
    private fun restoreCredentials(
        preferences: SharedPreferences,
        key: String,
        previousStorages: List<Storage>
    ) {
        val imported = readStorages(preferences, key)
        val previousSecrets = previousStorages.collectSecrets()
        val storages = imported.map { storage ->
            if (storage.isSecretMissing) storage.withSecret(previousSecrets[storage.id]) else storage
        }
        val secrets = storages.collectSecrets()
        val encryptedSecrets = if (secrets.isEmpty()) {
            null
        } else {
            try {
                EncryptedSecrets.encrypt(StoragesSettingLiveData.encodeSecrets(secrets))
            } catch (e: Exception) {
                e.logFailure(LOG_TAG, "Cannot encrypt secrets")
                null
            }
        }
        preferences.edit {
            if (preferences.contains(key)) {
                putString(key, StorageListJson.encode(storages.withoutSecrets()))
            }
            if (encryptedSecrets != null) {
                putString(StoragesSettingLiveData.secretsKey(key), encryptedSecrets)
            } else {
                remove(StoragesSettingLiveData.secretsKey(key))
            }
        }
    }

    /**
     * The password of the built-in FTP server is stored encrypted. An older export has it in
     * plain text and it is encrypted here. A newer export does not have it; then the current
     * one stays, because the key is kept when the file lacks it.
     */
    private fun restoreFtpServerPassword(preferences: SharedPreferences, key: String) {
        val stored = preferences.getString(key, null) ?: return
        if (stored.isEmpty() || EncryptedSecrets.isEncrypted(stored)) {
            return
        }
        try {
            preferences.edit { putString(key, EncryptedSecrets.encrypt(stored)) }
        } catch (e: Exception) {
            e.logFailure(LOG_TAG, "Cannot encrypt the FTP server password")
            preferences.edit { remove(key) }
        }
    }

    // The instance the settings themselves use.
    private fun defaultPreferences(): SharedPreferences = defaultSharedPreferences

    private fun pathPreferences(): SharedPreferences =
        application.getSharedPreferences(
            "${PreferenceManagerCompat.getDefaultSharedPreferencesName(application)}_path",
            PreferenceManagerCompat.defaultSharedPreferencesMode
        )

    private fun InputStream.readAtMost(maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = read(buffer)
            if (count < 0) {
                break
            }
            total += count
            if (total > maxBytes) {
                throw TransferException(TransferException.Kind.INVALID)
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    class TransferException(val kind: Kind) : Exception() {
        enum class Kind {
            INVALID,
            UNSUPPORTED
        }
    }
}
