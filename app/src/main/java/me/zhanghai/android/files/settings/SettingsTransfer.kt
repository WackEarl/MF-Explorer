/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.app.migratePathSettingsKeys
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageListJson
import me.zhanghai.android.files.storage.collectSecrets
import me.zhanghai.android.files.storage.hasSecret
import me.zhanghai.android.files.storage.isSecretMissing
import me.zhanghai.android.files.storage.signInTarget
import me.zhanghai.android.files.storage.withNewId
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

    /**
     * Writes the settings to [uri]. The per-folder settings are cut to [MAX_ENTRIES] entries, the
     * most an import takes, so that a backup can always be imported again.
     *
     * @return the number of per-folder entries that did not fit and are not in the file, 0 if
     *     nothing is missing
     */
    fun exportTo(uri: Uri, secrets: EncryptedSecrets = EncryptedSecrets.default): Int {
        val (pathValues, omitted) = limitPathPreferences(pathPreferences().all)
        val json = JSONObject()
            .put("format", FORMAT)
            .put("preferences", encodePreferences(exportablePreferences(secrets)))
            .put("pathPreferences", encodePreferences(pathValues))
            .put("sftpHostKeys", HostKeys.exportText() ?: JSONObject.NULL)
        // Written straight to the chosen file, without a temporary copy in the cache. Mode "wt":
        // the default "w" does not truncate on every provider since Android 10, so a longer
        // earlier file would leave its tail behind the new JSON.
        application.contentResolver.openOutputStream(uri, "wt")?.use { output ->
            output.write(json.toString().toByteArray(Charsets.UTF_8))
        } ?: throw IOException("Could not open the settings file")
        return omitted
    }

    /**
     * The first [MAX_ENTRIES] of [all] by key, and how many entries are left out. The same input
     * gives the same entries, so two exports of the same settings have the same folders.
     */
    internal fun limitPathPreferences(all: Map<String, *>): Pair<Map<String, *>, Int> {
        if (all.size <= MAX_ENTRIES) {
            return all to 0
        }
        val kept = all.keys.sorted().take(MAX_ENTRIES)
        return kept.associateWith { all[it] } to all.size - kept.size
    }

    fun read(uri: Uri): String {
        val text = application.contentResolver.openInputStream(uri)?.use { input ->
            String(input.readAtMost(MAX_BYTES), Charsets.UTF_8)
        } ?: throw IOException("Could not open the settings file")
        validate(text)
        return text
    }

    /**
     * Replaces the settings with the ones in [text]. The app ends right after this, so every write
     * is synchronous, and everything that can fail (parsing, checking, encrypting the credentials)
     * is done first, before the first setting is overwritten: an import that cannot be prepared
     * changes nothing. Only the settings in [IMPORTABLE] are taken from the file, the built-in FTP
     * server settings and the SFTP host keys of this device stay as they are. A file with an
     * unreadable storage list is invalid as a whole; any other parcel value that cannot be read
     * is skipped.
     *
     * @throws TransferException if [text] is not a settings file of this app
     * @throws IOException if the credentials cannot be encrypted or a setting cannot be stored
     */
    fun importFrom(text: String, secrets: EncryptedSecrets = EncryptedSecrets.default) {
        val json = validate(text)
        val prepared = prepareImport(json, secrets)
        putAll(defaultPreferences(), prepared.preferences)
        putAll(pathPreferences(), prepared.pathPreferences)
        // A file exported from 2.1.7 still has plaintext path suffixes.
        migratePathSettingsKeys()
    }

    internal enum class ValueType { BOOLEAN, INT, FLOAT, STRING, ENUM }

    /**
     * The settings a file may set, with the type they are stored in. Anything else in the
     * `preferences` section is ignored, so a file cannot plant keys the app does not know. A new
     * setting is not importable until it is added here or to [EXCLUDED]; the test
     * `SettingsTransferAllowlistTest.everySettingIsClassified` insists on one of the two.
     */
    private val IMPORTABLE = mapOf(
        R.string.pref_key_file_list_restore_tabs to ValueType.BOOLEAN,
        R.string.pref_key_file_list_persistent_drawer_open to ValueType.BOOLEAN,
        R.string.pref_key_trash_enabled to ValueType.BOOLEAN,
        R.string.pref_key_file_list_show_hidden_files to ValueType.BOOLEAN,
        R.string.pref_key_material_design_3 to ValueType.BOOLEAN,
        R.string.pref_key_black_night_mode to ValueType.BOOLEAN,
        R.string.pref_key_file_list_animation to ValueType.BOOLEAN,
        R.string.pref_key_show_pdf_thumbnail_pre_28 to ValueType.BOOLEAN,
        R.string.pref_key_show_folder_preview to ValueType.BOOLEAN,
        R.string.pref_key_read_remote_files_for_thumbnail to ValueType.BOOLEAN,
        R.string.pref_key_debug_log to ValueType.BOOLEAN,
        R.string.pref_key_cache_remote_files_on_disk to ValueType.BOOLEAN,
        R.string.pref_key_video_player_loop to ValueType.BOOLEAN,
        R.string.pref_key_playback_remember_position to ValueType.BOOLEAN,
        R.string.pref_key_audio_pause_on_headphones_unplug to ValueType.BOOLEAN,
        R.string.pref_key_audio_folder_cover to ValueType.BOOLEAN,
        R.string.pref_key_trash_auto_empty_days to ValueType.INT,
        R.string.pref_key_video_player_speed to ValueType.FLOAT,
        // The resource id and parcel values are stored as strings. Only the type is checked here.
        // The content of the storage list is checked by `validate`, the other parcel values by
        // `withoutUnreadableParcelValues`.
        R.string.pref_key_file_list_default_directory to ValueType.STRING,
        R.string.pref_key_file_list_open_tabs to ValueType.STRING,
        R.string.pref_key_file_list_sort_options to ValueType.STRING,
        R.string.pref_key_create_archive_type to ValueType.STRING,
        R.string.pref_key_archive_file_name_encoding to ValueType.STRING,
        R.string.pref_key_standard_directory_settings to ValueType.STRING,
        R.string.pref_key_bookmark_directories to ValueType.STRING,
        R.string.pref_key_storages to ValueType.STRING,
        // The enum settings are stored as the ordinal of the value, as a string, and read with
        // `toInt()`: a text that is no integer would crash them. An ordinal out of range is
        // allowed, the setting then falls back to its default (so a file of a newer version still
        // imports).
        R.string.pref_key_file_list_view_type to ValueType.ENUM,
        R.string.pref_key_theme_color to ValueType.ENUM,
        R.string.pref_key_night_mode to ValueType.ENUM,
        R.string.pref_key_file_name_ellipsize to ValueType.ENUM,
        R.string.pref_key_root_strategy to ValueType.ENUM,
        R.string.pref_key_open_apk_default_action to ValueType.ENUM
    )

    /**
     * The settings of this device that a file never changes: the built-in FTP server (a file must
     * not open it) and the encrypted storage secrets. The SFTP host keys are not a preference;
     * they are not imported either.
     */
    private val EXCLUDED = listOf(
        R.string.pref_key_ftp_server_anonymous_login,
        R.string.pref_key_ftp_server_username,
        R.string.pref_key_ftp_server_password,
        R.string.pref_key_ftp_server_port,
        R.string.pref_key_ftp_server_home_directory,
        R.string.pref_key_ftp_server_writable
    )

    private const val MAX_ENTRIES = 1000
    private const val MAX_KEY_LENGTH = 2048
    private const val MAX_TRASH_AUTO_EMPTY_DAYS = 3650
    private const val MAX_VIDEO_PLAYER_SPEED = 16f

    internal fun importableKeys(): Map<String, ValueType> =
        IMPORTABLE.mapKeys { (resId, _) -> application.getString(resId) }

    internal fun excludedKeys(): Set<String> {
        val storagesKey = application.getString(R.string.pref_key_storages)
        return EXCLUDED.mapTo(LinkedHashSet()) { application.getString(it) } +
            StoragesSettingLiveData.secretsKey(storagesKey)
    }

    /**
     * The entries of the `preferences` section that this app imports. Unknown keys are dropped;
     * a known key with another type or a value out of range makes the file invalid.
     */
    private fun checkPreferences(values: Map<String, Any>): Map<String, Any> {
        val importable = importableKeys()
        val checked = LinkedHashMap<String, Any>()
        for ((key, value) in values) {
            val type = importable[key] ?: continue
            if (!isValid(key, type, value)) {
                invalid()
            }
            checked[key] = value
        }
        return checked
    }

    private fun isValid(key: String, type: ValueType, value: Any): Boolean =
        when (type) {
            ValueType.BOOLEAN -> value is Boolean
            ValueType.INT -> value is Int && isInRange(key, value)
            ValueType.FLOAT -> value is Float && value.isFinite() && isInRange(key, value)
            ValueType.STRING -> value is String
            ValueType.ENUM -> isEnumOrdinal(value)
        }

    /** An enum setting is a string with an integer in it, see [IMPORTABLE]. */
    private fun isEnumOrdinal(value: Any): Boolean = value is String && value.toIntOrNull() != null

    /** The two numbers with a limit; every other number is only checked for its type. */
    private fun isInRange(key: String, value: Number): Boolean =
        when (key) {
            application.getString(R.string.pref_key_trash_auto_empty_days) ->
                value.toInt() in 0..MAX_TRASH_AUTO_EMPTY_DAYS
            application.getString(R.string.pref_key_video_player_speed) ->
                value.toFloat() > 0f && value.toFloat() <= MAX_VIDEO_PLAYER_SPEED
            else -> true
        }

    private fun invalid(): Nothing = throw TransferException(TransferException.Kind.INVALID)

    /**
     * The per-folder view and sort settings: only the view type and the sort options with a suffix
     * for the folder, always as a string. The view type is an enum ordinal like the settings in
     * [IMPORTABLE], so it has to be an integer.
     */
    private fun checkPathPreferences(values: Map<String, Any>): Map<String, Any> {
        val viewTypePrefix = application.getString(R.string.pref_key_file_list_view_type) + "_"
        val prefixes = listOf(viewTypePrefix,
            application.getString(R.string.pref_key_file_list_sort_options) + "_")
        for ((key, value) in values) {
            val prefix = prefixes.firstOrNull { key.startsWith(it) }
            if (prefix == null || key.length == prefix.length || value !is String) {
                invalid()
            }
            if (prefix == viewTypePrefix && !isEnumOrdinal(value)) {
                invalid()
            }
        }
        return values
    }

    /** What an import writes, all of it computed before the first write. */
    private class PreparedImport(
        val preferences: Map<String, Any>,
        val pathPreferences: Map<String, Any>
    )

    private fun prepareImport(json: JSONObject, secrets: EncryptedSecrets): PreparedImport {
        val preferences = defaultPreferences()
        val storagesKey = application.getString(R.string.pref_key_storages)
        val ftpServerPasswordKey = application.getString(R.string.pref_key_ftp_server_password)
        // Exports do not contain credentials, so remember the current ones for storages that the
        // imported file also has.
        val previousStorages = readStorages(preferences.all, storagesKey, secrets)
        val storedSecrets = preferences.getString(StoragesSettingLiveData.secretsKey(storagesKey), null)
        val imported = withoutUnreadableParcelValues(
            checkPreferences(decodePreferences(json.getJSONObject("preferences")))
        )
        val values = mergeKept(
            preferences, imported,
            keepIfMissing = keysKeptIfMissing() + storagesKey +
                StoragesSettingLiveData.secretsKey(storagesKey) + ftpServerPasswordKey
        )
        // If the file has no storage list and the one of this device cannot be read, the list and
        // its credentials stay as they are.
        val storedStorages = values[storagesKey] as? String
        if (storagesKey in imported || storedStorages == null || isStorageList(storedStorages)) {
            prepareCredentials(values, storagesKey, previousStorages, storedSecrets, secrets)
        }
        prepareFtpServerPassword(values, ftpServerPasswordKey, secrets)
        return PreparedImport(
            values,
            withoutUnreadableParcelValues(
                checkPathPreferences(decodePreferences(json.getJSONObject("pathPreferences")))
            )
        )
    }

    /** The type of the parcel value stored under [key], or null if it has none. */
    private fun parcelValueType(key: String): ParcelValueType<*>? {
        val sortOptionsKey = application.getString(R.string.pref_key_file_list_sort_options)
        return when {
            key == sortOptionsKey || key.startsWith(sortOptionsKey + "_") ->
                ParcelValueType.FILE_SORT_OPTIONS
            key == application.getString(R.string.pref_key_file_list_default_directory) ->
                ParcelValueType.PATH
            key == application.getString(R.string.pref_key_file_list_open_tabs) ->
                ParcelValueType.OPEN_TABS
            key == application.getString(R.string.pref_key_standard_directory_settings) ->
                ParcelValueType.STANDARD_DIRECTORY_SETTINGS
            key == application.getString(R.string.pref_key_bookmark_directories) ->
                ParcelValueType.BOOKMARK_DIRECTORIES
            else -> null
        }
    }

    /** [values] without the parcel values that the settings could not read. */
    private fun withoutUnreadableParcelValues(values: Map<String, Any>): Map<String, Any> =
        values.filter { (key, value) ->
            val type = parcelValueType(key) ?: return@filter true
            try {
                type.decode(value as String)
                true
            } catch (ignored: Exception) {
                // Only the name of the setting: no value, and no suffix that stands for a folder.
                val sortOptionsKey =
                    application.getString(R.string.pref_key_file_list_sort_options)
                val name = if (key.startsWith(sortOptionsKey)) sortOptionsKey else key
                Log.w(LOG_TAG, "Skipping the unreadable value of $name")
                false
            }
        }

    /** @throws Exception if [stored] is not a storage list, in either format. */
    private fun decodeStorageList(stored: String): List<Storage> =
        if (StorageListJson.isJson(stored)) {
            StorageListJson.decode(stored)
        } else {
            StorageListJson.decodeLegacyParcel(stored)
        }

    private fun isStorageList(stored: String): Boolean =
        try {
            decodeStorageList(stored)
            true
        } catch (ignored: Exception) {
            false
        }

    private fun validate(text: String): JSONObject {
        val json = parse(text)
        try {
            val preferences = checkPreferences(decodePreferences(json.getJSONObject("preferences")))
            // An unreadable storage list would replace the one of this device with nothing.
            val storagesKey = application.getString(R.string.pref_key_storages)
            (preferences[storagesKey] as String?)?.let { decodeStorageList(it) }
            checkPathPreferences(decodePreferences(json.getJSONObject("pathPreferences")))
            // Read as text so that a file of another shape is rejected, but never imported.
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
        if (encoded.length() > MAX_ENTRIES) {
            invalid()
        }
        val values = LinkedHashMap<String, Any>(encoded.length())
        val keys = encoded.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.length > MAX_KEY_LENGTH) {
                invalid()
            }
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
        val editor = preferences.edit()
        editor.clear()
        putValues(editor, mergeKept(preferences, values, keepIfMissing))
        if (!editor.commit()) {
            throw IOException("Could not store settings")
        }
    }

    /**
     * [values], plus the current value in [preferences] of every key of [keepIfMissing] that
     * [values] lacks.
     */
    private fun mergeKept(
        preferences: SharedPreferences,
        values: Map<String, Any>,
        keepIfMissing: Set<String>
    ): MutableMap<String, Any> {
        val merged = LinkedHashMap<String, Any>()
        val current = preferences.all
        for (key in keepIfMissing) {
            if (key !in values) {
                current[key]?.let { merged[key] = it }
            }
        }
        merged.putAll(values)
        return merged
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
    private fun exportablePreferences(secrets: EncryptedSecrets): Map<String, *> {
        val preferences = defaultPreferences()
        val storagesKey = application.getString(R.string.pref_key_storages)
        val ftpServerPasswordKey = application.getString(R.string.pref_key_ftp_server_password)
        val values = LinkedHashMap<String, Any?>(preferences.all)
        values.remove(StoragesSettingLiveData.secretsKey(storagesKey))
        values.remove(ftpServerPasswordKey)
        val stored = preferences.getString(storagesKey, null)
        if (stored != null) {
            values[storagesKey] =
                StorageListJson.encode(
                    readStorages(preferences.all, storagesKey, secrets).withoutSecrets()
                )
        }
        return values
    }

    private fun readStorages(
        preferences: Map<String, *>,
        key: String,
        secrets: EncryptedSecrets
    ): List<Storage> {
        val stored = preferences[key] as? String ?: return emptyList()
        return try {
            if (StorageListJson.isJson(stored)) {
                val storageSecrets = (preferences[StoragesSettingLiveData.secretsKey(key)] as? String)
                    ?.let { secrets.decryptOrNull(it) }
                    ?.let { StoragesSettingLiveData.decodeSecrets(it) }
                    .orEmpty()
                StorageListJson.decode(stored).withSecrets(storageSecrets)
            } else {
                StorageListJson.decodeLegacyParcel(stored)
            }
        } catch (e: Exception) {
            e.logFailure(LOG_TAG, "Cannot read the stored storages")
            emptyList()
        }
    }

    /**
     * Puts the imported storages in [values] in the current format. A storage from an older export
     * brings its credentials with it; a storage without credentials gets the credentials it had on
     * this device before the import, if it was there with the same sign-in (see
     * [signInTarget]). Any other storage stays without credentials, and the user enters them again
     * in its edit screen. Nothing is written here.
     *
     * Credentials are stored by storage id, so afterwards no two imported servers share an id, see
     * [withOwnIds].
     *
     * @throws IOException if the credentials cannot be encrypted
     */
    private fun prepareCredentials(
        values: MutableMap<String, Any>,
        key: String,
        previousStorages: List<Storage>,
        storedSecrets: String?,
        secrets: EncryptedSecrets
    ) {
        val secretsKey = StoragesSettingLiveData.secretsKey(key)
        // [values] already has the stored credentials of this device. The imported storages are
        // read without them, or they would get them by id alone.
        val importedValues = values - secretsKey
        if (StoragesSettingLiveData.isUnreadable(storedSecrets, secrets)) {
            // Credentials stored on this device that cannot be read now stay as they are (#526),
            // and so do the credentials of an old export, which cannot be merged with them.
            storedSecrets?.let { values[secretsKey] = it }
            if (values[key] is String) {
                val storages = withOwnIds(
                    readStorages(importedValues, key, secrets), previousStorages,
                    areSecretsUnreadable = true
                )
                values[key] = StorageListJson.encode(storages.withoutSecrets())
            }
            return
        }
        val imported = withOwnIds(
            readStorages(importedValues, key, secrets), previousStorages,
            areSecretsUnreadable = false
        )
        val previousSecrets = previousStorages.collectSecrets()
        val storages = imported.map { storage ->
            if (storage.isSecretMissing) storage.withSecret(previousSecrets[storage.id]) else storage
        }
        // A storage whose credential is still missing is a placeholder, not a credential to store.
        val storageSecrets =
            storages.filter { it.hasSecret && !it.isSecretMissing }.collectSecrets()
        if (storageSecrets.isEmpty()) {
            values.remove(secretsKey)
        } else {
            values[secretsKey] = try {
                secrets.encrypt(StoragesSettingLiveData.encodeSecrets(storageSecrets))
            } catch (e: Exception) {
                throw IOException("Could not encrypt the storage credentials", e)
            }
        }
        if (values[key] is String) {
            values[key] = StorageListJson.encode(storages.withoutSecrets())
        }
    }

    /**
     * [imported], where no two servers share an id. In the order of the list, a server keeps its
     * id only if no earlier one has kept it, and
     * - this device has the id, and all its storages with it have the same [signInTarget], or
     * - this device does not have the id, and the stored credentials can be read. If they cannot,
     *   the ids they are stored under are unknown.
     *
     * Every other server gets a new id.
     */
    private fun withOwnIds(
        imported: List<Storage>,
        previousStorages: List<Storage>,
        areSecretsUnreadable: Boolean
    ): List<Storage> {
        val keptIds = mutableSetOf<Long>()
        return imported.map { storage ->
            val target = storage.signInTarget ?: return@map storage
            val sameId = previousStorages.filter { it.id == storage.id }
            val mayKeepId = if (sameId.isEmpty()) {
                !areSecretsUnreadable
            } else {
                sameId.all { it.signInTarget == target }
            }
            if (mayKeepId && keptIds.add(storage.id)) storage else storage.withNewId()
        }
    }

    /**
     * The password of the built-in FTP server is stored encrypted. A file never sets it, the
     * current one stays; if this device still has it in plain text from an earlier version, it is
     * encrypted here. Nothing is written here.
     *
     * @throws IOException if the password cannot be encrypted
     */
    private fun prepareFtpServerPassword(
        values: MutableMap<String, Any>,
        key: String,
        secrets: EncryptedSecrets
    ) {
        val stored = values[key] as? String ?: return
        if (stored.isEmpty() || secrets.isEncrypted(stored)) {
            return
        }
        values[key] = try {
            secrets.encrypt(stored)
        } catch (e: Exception) {
            throw IOException("Could not encrypt the FTP server password", e)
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
