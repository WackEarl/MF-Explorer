/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.edit
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageListJson
import me.zhanghai.android.files.storage.StorageSecret
import me.zhanghai.android.files.storage.StorageSecrets
import me.zhanghai.android.files.storage.collectSecrets
import me.zhanghai.android.files.storage.hasSecret
import me.zhanghai.android.files.storage.isSecretMissing
import me.zhanghai.android.files.storage.withSecrets
import me.zhanghai.android.files.storage.withoutSecrets
import me.zhanghai.android.files.util.logFailure
import org.json.JSONException
import org.json.JSONObject

/**
 * The storage list. It is stored as JSON without credentials, and the credentials are stored
 * separately, encrypted with a key in the Android Keystore.
 *
 * Earlier versions stored the list as a Base64 Parcel that included the credentials in plain
 * text. Such a value is read once and written again in the new format, losing nothing. If the
 * credentials cannot be encrypted, the old value stays until a later attempt succeeds.
 *
 * If the stored credentials cannot be decrypted, the storages are still loaded, but without their
 * credentials, so that the user can enter them again.
 */
class StoragesSettingLiveData(
    @StringRes keyRes: Int,
    private val defaultValue: List<Storage>,
    private val encryption: EncryptedSecrets = EncryptedSecrets.default
) : SettingLiveData<List<Storage>>(null, keyRes, null, 0) {
    init {
        init()
    }

    override fun getDefaultValue(@androidx.annotation.AnyRes defaultValueRes: Int): List<Storage> =
        defaultValue

    override fun getValue(
        sharedPreferences: SharedPreferences,
        key: String,
        defaultValue: List<Storage>
    ): List<Storage> =
        synchronized(lock) {
            val stored = sharedPreferences.getString(key, null) ?: return defaultValue
            try {
                if (StorageListJson.isJson(stored)) {
                    val storages = StorageListJson.decode(stored)
                    storages.withSecrets(readSecrets(sharedPreferences, key))
                } else {
                    migrateLegacyParcel(sharedPreferences, key, stored)
                }
            } catch (e: Exception) {
                e.logFailure(LOG_TAG, "Failure in getValue")
                defaultValue
            }
        }

    override fun putValue(
        sharedPreferences: SharedPreferences,
        key: String,
        value: List<Storage>
    ) {
        synchronized(lock) {
            if (isUnreadable(sharedPreferences.getString(secretsKey(key), null), encryption)) {
                // Never replace or remove stored credentials that cannot be read now: the key may
                // be back later. The list is saved without credentials, and credentials entered
                // in this save are not stored, because they cannot be merged with the unreadable
                // ones. That is a known limit: if the key is lost for good, no credentials can be
                // stored until the stored ones are removed by other means.
                Log.w(LOG_TAG, "The stored credentials cannot be read, so they are left as they are")
                sharedPreferences.edit {
                    putString(key, StorageListJson.encode(value.withoutSecrets()))
                }
                return
            }
            // A storage whose credential is missing is a placeholder, not a credential to store.
            val secrets = value.filter { it.hasSecret && !it.isSecretMissing }.collectSecrets()
            val encryptedSecrets = encryptSecretsOrNull(secrets)
            if (encryptedSecrets == null && secrets.isNotEmpty()) {
                val stored = sharedPreferences.getString(key, null)
                if (stored != null && !StorageListJson.isJson(stored)) {
                    // Keep the old value, which still has the credentials, rather than lose them.
                    return
                }
            }
            sharedPreferences.edit {
                putString(key, StorageListJson.encode(value.withoutSecrets()))
                if (encryptedSecrets != null) {
                    putString(secretsKey(key), encryptedSecrets)
                } else if (secrets.isEmpty()) {
                    remove(secretsKey(key))
                }
                // Otherwise keep the credentials stored before; they are matched by storage id.
            }
        }
    }

    /** Loads the storage list and its credentials again, for a change made outside this class. */
    fun reload() {
        loadValue()
    }

    /** Whether credentials are stored that cannot be read now. */
    fun hasUnreadableSecrets(): Boolean =
        synchronized(lock) {
            isUnreadable(defaultSharedPreferences.getString(secretsKey(key), null), encryption)
        }

    /**
     * Removes the stored credentials, but only if they cannot be read now: the key may be back
     * since the caller last looked. The storage list is not changed.
     *
     * @return whether the credentials were removed.
     */
    fun resetSecrets(): Boolean =
        synchronized(lock) {
            val secretsKey = secretsKey(key)
            if (isUnreadable(defaultSharedPreferences.getString(secretsKey, null), encryption)) {
                Log.w(LOG_TAG, "Removing the stored credentials that cannot be read")
                defaultSharedPreferences.edit { remove(secretsKey) }
                true
            } else {
                false
            }
        }

    /** The credentials are stored under their own key, and a change of only them must reload too. */
    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (key == secretsKey(this.key)) {
            loadValue()
        } else {
            super.onSharedPreferenceChanged(sharedPreferences, key)
        }
    }

    private fun migrateLegacyParcel(
        sharedPreferences: SharedPreferences,
        key: String,
        stored: String
    ): List<Storage> {
        val storages = StorageListJson.decodeLegacyParcel(stored)
        val secrets = storages.collectSecrets()
        val encryptedSecrets = encryptSecretsOrNull(secrets)
        if (encryptedSecrets != null || secrets.isEmpty()) {
            sharedPreferences.edit {
                if (encryptedSecrets != null) {
                    putString(secretsKey(key), encryptedSecrets)
                }
                putString(key, StorageListJson.encode(storages.withoutSecrets()))
            }
        }
        return storages
    }

    private fun readSecrets(sharedPreferences: SharedPreferences, key: String): StorageSecrets {
        val stored = sharedPreferences.getString(secretsKey(key), null) ?: return emptyMap()
        val plainText = encryption.decryptOrNull(stored) ?: return emptyMap()
        return try {
            decodeSecrets(plainText)
        } catch (e: Exception) {
            e.logFailure(LOG_TAG, "Cannot read stored secrets")
            emptyMap()
        }
    }

    private fun encryptSecretsOrNull(secrets: StorageSecrets): String? =
        if (secrets.isEmpty()) {
            null
        } else {
            try {
                encryption.encrypt(encodeSecrets(secrets))
            } catch (e: Exception) {
                e.logFailure(LOG_TAG, "Cannot encrypt secrets")
                null
            }
        }

    companion object {
        private const val LOG_TAG = "StoragesSettingLiveData"
        private const val SECRETS_KEY_SUFFIX = "_secrets"

        private val lock = Any()

        fun secretsKey(key: String): String = key + SECRETS_KEY_SUFFIX

        /** Whether [storedSecrets], the stored credentials if there are any, cannot be read. */
        fun isUnreadable(storedSecrets: String?, encryption: EncryptedSecrets): Boolean =
            storedSecrets != null && decodeSecretsOrNull(storedSecrets, encryption) == null

        private fun decodeSecretsOrNull(
            storedSecrets: String,
            encryption: EncryptedSecrets
        ): StorageSecrets? =
            encryption.decryptOrNull(storedSecrets)?.let { plainText ->
                try {
                    decodeSecrets(plainText)
                } catch (e: JSONException) {
                    e.logFailure(LOG_TAG, "Cannot read stored secrets")
                    null
                } catch (e: IllegalArgumentException) {
                    // A storage id that is not a number.
                    e.logFailure(LOG_TAG, "Cannot read stored secrets")
                    null
                }
            }

        fun encodeSecrets(secrets: StorageSecrets): String {
            val json = JSONObject()
            for ((id, secret) in secrets) {
                json.put(id.toString(), secret.toJson())
            }
            return json.toString()
        }

        fun decodeSecrets(plainText: String): StorageSecrets {
            val json = JSONObject(plainText)
            val secrets = LinkedHashMap<Long, StorageSecret>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                StorageSecret.fromJson(json.getJSONObject(id))?.let { secrets[id.toLong()] = it }
            }
            return secrets
        }
    }
}

/**
 * A string setting whose value is stored encrypted with a key in the Android Keystore, such as
 * the password of the built-in FTP server. A plain text value from an earlier version is read
 * once and written again encrypted. If the stored value cannot be decrypted, the default is
 * returned.
 */
class EncryptedStringSettingLiveData(
    @StringRes keyRes: Int,
    @StringRes defaultValueRes: Int,
    private val encryption: EncryptedSecrets = EncryptedSecrets.default
) : SettingLiveData<String>(null, keyRes, null, defaultValueRes) {
    init {
        init()
    }

    override fun getDefaultValue(@StringRes defaultValueRes: Int): String =
        me.zhanghai.android.files.app.application.getString(defaultValueRes)

    override fun getValue(
        sharedPreferences: SharedPreferences,
        key: String,
        defaultValue: String
    ): String =
        synchronized(lock) {
            val stored = sharedPreferences.getString(key, null) ?: return defaultValue
            if (encryption.isEncrypted(stored)) {
                encryption.decryptOrNull(stored) ?: defaultValue
            } else {
                if (stored.isNotEmpty()) {
                    try {
                        val encrypted = encryption.encrypt(stored)
                        sharedPreferences.edit { putString(key, encrypted) }
                    } catch (e: Exception) {
                        e.logFailure(LOG_TAG, "Cannot encrypt the stored value")
                    }
                }
                stored
            }
        }

    override fun putValue(sharedPreferences: SharedPreferences, key: String, value: String) {
        synchronized(lock) {
            if (value.isEmpty()) {
                sharedPreferences.edit { putString(key, value) }
                return
            }
            val encrypted = try {
                encryption.encrypt(value)
            } catch (e: Exception) {
                e.logFailure(LOG_TAG, "Cannot encrypt the value")
                // Never fall back to storing the value in plain text.
                return
            }
            sharedPreferences.edit { putString(key, encrypted) }
        }
    }

    companion object {
        private const val LOG_TAG = "EncryptedStringSettingLiveData"

        private val lock = Any()
    }
}
