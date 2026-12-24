/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import android.util.Base64
import me.zhanghai.android.files.app.application
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.io.File
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Properties

/**
 * Remembers the first key for a host and rejects a later one that does not match.
 * The first connection is still trusted; a changed key is not.
 */
internal object HostKeys : HostKeyVerifier {
    // Entries are stored as "host:port#type=fingerprint"; the older "host:port=fingerprint" stays
    // readable and is upgraded on the next successful verification.
    private const val TYPE_SEPARATOR = "#"

    private val file: File
        get() = File(application.filesDir, "sftp-host-keys.properties")

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val fingerprint = fingerprint(key)
        val id = "$hostname:$port"
        val typedId = "$id$TYPE_SEPARATOR${KeyType.fromKey(key)}"
        synchronized(this) {
            val stored = read()
            val known = stored.getProperty(typedId)
            val legacy = stored.getProperty(id)
            val accepted = when {
                known != null -> known == fingerprint
                // A known host that does not offer its stored type any more is never trusted with a
                // second type; the stored key is reset on the server screen instead.
                storedTypes(stored, id).isNotEmpty() -> false
                else -> legacy == null || legacy == fingerprint
            }
            if (accepted && known == null) {
                // First contact, or an entry from before key types were stored whose fingerprint
                // matches: record the type and drop the legacy entry.
                stored.remove(id)
                stored.setProperty(typedId, fingerprint)
                write(stored)
            }
            return accepted
        }
    }

    fun forget(hostname: String, port: Int) {
        val id = "$hostname:$port"
        synchronized(this) {
            val stored = read()
            val keys = stored.stringPropertyNames().filter { it == id || it.startsWith("$id$TYPE_SEPARATOR") }
            if (keys.isNotEmpty()) {
                keys.forEach { stored.remove(it) }
                write(stored)
            }
        }
    }

    internal fun exportText(): String? =
        synchronized(this) {
            restoreBackup()
            if (!file.isFile) null else file.readText()
        }

    internal fun replaceText(text: String?) {
        synchronized(this) {
            restoreBackup()
            if (text == null) {
                file.delete()
                return
            }
            val temporary = File(file.parentFile, "${file.name}.tmp")
            val backup = File(file.parentFile, "${file.name}.bak")
            temporary.writeText(text)
            if (file.exists()) {
                if (backup.exists() && !backup.delete()) {
                    temporary.delete()
                    throw java.io.IOException("Could not replace ${file.name}")
                }
                if (!file.renameTo(backup)) {
                    temporary.delete()
                    throw java.io.IOException("Could not replace ${file.name}")
                }
            }
            if (!temporary.renameTo(file)) {
                if (backup.exists()) {
                    backup.renameTo(file)
                }
                temporary.delete()
                throw java.io.IOException("Could not replace ${file.name}")
            }
            backup.delete()
        }
    }

    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> =
        synchronized(this) { storedTypes(read(), "$hostname:$port") }

    private fun storedTypes(stored: Properties, id: String): List<String> {
        val prefix = "$id$TYPE_SEPARATOR"
        return stored.stringPropertyNames().filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }.sorted()
    }

    private fun fingerprint(key: PublicKey): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.encoded)
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    private fun restoreBackup() {
        val backup = File(file.parentFile, "${file.name}.bak")
        if (!file.exists() && backup.isFile) {
            backup.renameTo(file)
        }
    }

    private fun read(): Properties {
        restoreBackup()
        val properties = Properties()
        val hostKeys = file
        if (hostKeys.isFile) {
            hostKeys.inputStream().use { properties.load(it) }
        }
        return properties
    }

    private fun write(properties: Properties) {
        file.outputStream().use { properties.store(it, null) }
    }
}
