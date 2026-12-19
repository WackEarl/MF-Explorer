/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import java8.nio.file.Path
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.settings.PathSettingsKeys

/**
 * Persists per-file playback resume positions keyed only by the SHA-256 hash of the file's
 * canonical URI (via [PathSettingsKeys]), so no plaintext paths are stored.
 *
 * Positions are kept in a dedicated [SharedPreferences] file outside the exported app settings
 * and bounded by an LRU limit. Shared by the video player and future media players.
 */
class PlaybackPositionStore internal constructor(
    private val preferences: SharedPreferences,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private var lastOrder: Long = UNINITIALIZED_ORDER

    init {
        require(maxEntries > 0) { "maxEntries must be positive: $maxEntries" }
    }

    constructor(context: Context, maxEntries: Int = DEFAULT_MAX_ENTRIES) : this(
        (context.applicationContext ?: context).getSharedPreferences(
            PREFS_NAME, Context.MODE_PRIVATE
        ),
        maxEntries
    )

    @Synchronized
    fun get(key: String): Long? {
        val raw = preferences.getString(key, null)
        val entry = raw?.let(::parseEntry)
        return if (entry == null || entry.positionMs < MIN_POSITION_MS) {
            if (raw != null) {
                preferences.edit { remove(key) }
            }
            null
        } else {
            val order = nextOrder()
            preferences.edit { putString(key, formatEntry(entry.positionMs, order)) }
            entry.positionMs
        }
    }

    @Synchronized
    fun save(key: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) {
            return
        }
        if (!shouldStore(positionMs, durationMs)) {
            removeLocked(key)
            return
        }
        val order = nextOrder()
        val all = preferences.all
        val projectedSize = all.size + if (all.containsKey(key)) 0 else 1
        val keysToEvict = if (projectedSize > maxEntries) {
            evictionCandidates(all, key, projectedSize - maxEntries)
        } else {
            emptyList()
        }
        preferences.edit {
            for (evictKey in keysToEvict) {
                remove(evictKey)
            }
            putString(key, formatEntry(positionMs, order))
        }
    }

    @Synchronized
    fun remove(key: String) {
        removeLocked(key)
    }

    @Synchronized
    fun clear() {
        preferences.edit { clear() }
        lastOrder = 0L
    }

    private fun removeLocked(key: String) {
        if (preferences.contains(key)) {
            preferences.edit { remove(key) }
        }
    }

    private fun nextOrder(): Long {
        if (lastOrder == UNINITIALIZED_ORDER) {
            var maxOrder = 0L
            for (value in preferences.all.values) {
                val entry = parseEntry(value as? String) ?: continue
                if (entry.order > maxOrder) {
                    maxOrder = entry.order
                }
            }
            lastOrder = maxOrder
        }
        lastOrder += 1L
        return lastOrder
    }

    private fun evictionCandidates(
        all: Map<String, *>,
        keepKey: String,
        excess: Int
    ): List<String> =
        all.entries
            .asSequence()
            .filter { it.key != keepKey }
            .map { (entryKey, rawValue) ->
                entryKey to (parseEntry(rawValue as? String)?.order ?: Long.MIN_VALUE)
            }
            .sortedBy { it.second }
            .take(excess)
            .map { it.first }
            .toList()

    private data class Entry(val positionMs: Long, val order: Long)

    companion object {
        const val MIN_DURATION_MS = 5 * 60 * 1000L
        const val MIN_POSITION_MS = 10 * 1000L
        const val DEFAULT_MAX_ENTRIES = 500
        internal const val PREFS_NAME = "playback_positions"

        private const val FINISHED_TAIL_DIVISOR = 20L
        private const val UNINITIALIZED_ORDER = -1L
        private const val ENTRY_SEPARATOR = ':'

        fun keyFor(path: Path): String = PathSettingsKeys.suffixFor(path)

        fun keyFor(uri: Uri): String {
            val canonical = if (uri.isFileProviderUri) {
                uri.path?.let { Uri.decode(it).removePrefix("/") }?.takeIf { it.isNotEmpty() }
                    ?: uri.toString()
            } else {
                uri.toString()
            }
            return PathSettingsKeys.sha256Hex(canonical)
        }

        fun isFinished(positionMs: Long, durationMs: Long): Boolean =
            durationMs > 0L && positionMs >= durationMs - durationMs / FINISHED_TAIL_DIVISOR

        fun shouldStore(positionMs: Long, durationMs: Long): Boolean =
            durationMs >= MIN_DURATION_MS &&
                positionMs >= MIN_POSITION_MS &&
                !isFinished(positionMs, durationMs)

        private fun formatEntry(positionMs: Long, order: Long): String =
            "$positionMs$ENTRY_SEPARATOR$order"

        private fun parseEntry(raw: String?): Entry? {
            val separatorIndex = raw?.indexOf(ENTRY_SEPARATOR) ?: -1
            if (raw == null || separatorIndex <= 0 || separatorIndex >= raw.lastIndex) {
                return null
            }
            val positionMs = raw.substring(0, separatorIndex).toLongOrNull()
            val order = raw.substring(separatorIndex + 1).toLongOrNull()
            return if (positionMs != null && order != null && positionMs >= 0L) {
                Entry(positionMs, order)
            } else {
                null
            }
        }
    }
}
