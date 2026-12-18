/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One selected item, as far as renaming cares. */
data class BatchRenameItem(
    val name: String,
    val isDirectory: Boolean,
    /** Last modified time in milliseconds since the epoch. */
    val lastModifiedMillis: Long
)

enum class BatchRenameMode {
    PATTERN,
    SEARCH_REPLACE
}

/** What the user entered in the batch rename dialog. */
data class BatchRenameRules(
    val mode: BatchRenameMode = BatchRenameMode.PATTERN,
    val pattern: String = "{name}{n}.{ext}",
    val startNumber: Int = 1,
    /** Minimum digits of the counter, 0 for none. {n:3} in the pattern overrides it. */
    val padding: Int = 0,
    val search: String = "",
    val replacement: String = "",
    val regex: Boolean = false,
    val ignoreCase: Boolean = false,
    /** Search in the whole name instead of only the base name without extension. */
    val searchFullName: Boolean = false
)

/** Why a new name cannot be used. */
enum class BatchRenameProblem {
    EMPTY,
    INVALID,
    DUPLICATE,
    TOO_LONG,
    INVALID_REGEX,
    INVALID_PATTERN
}

class BatchRenamePreview(
    val oldName: String,
    val newName: String,
    val problem: BatchRenameProblem?
) {
    val isChanged: Boolean
        get() = oldName != newName
}

/** Computes the new names for a batch and checks them. */
object BatchRenamePlanner {
    private const val INVALID_REPLACEMENT = "\u0000"

    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val placeholder = Regex("\\{(name|ext|date|n(?::(\\d{1,2}))?)\\}")

    /**
     * The previews in the order of [items]. [parentOf] tells which folder an item is in, so that
     * items in different folders (from search results) may get the same name.
     * [caseInsensitiveDuplicates]: names that differ only in case count as the same name.
     * [restrictedCharacters]: characters that FAT-like storages and SMB reject, and a trailing dot
     * or space, are reported as invalid.
     */
    fun preview(
        items: List<BatchRenameItem>,
        parents: List<String> = List(items.size) { "" },
        rules: BatchRenameRules,
        zone: ZoneId = ZoneId.systemDefault(),
        caseInsensitiveDuplicates: Boolean = false,
        restrictedCharacters: Boolean = false
    ): List<BatchRenamePreview> {
        val names = mutableListOf<String>()
        var globalProblem: BatchRenameProblem? = null
        val regex = if (rules.mode == BatchRenameMode.SEARCH_REPLACE && rules.regex &&
            rules.search.isNotEmpty()
        ) {
            try {
                Regex(rules.search, if (rules.ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
            } catch (e: IllegalArgumentException) {
                globalProblem = BatchRenameProblem.INVALID_REGEX
                null
            }
        } else {
            null
        }
        if (rules.mode == BatchRenameMode.PATTERN && !isPatternValid(rules.pattern)) {
            globalProblem = BatchRenameProblem.INVALID_PATTERN
        }
        items.forEachIndexed { index, item ->
            names += if (globalProblem != null) {
                item.name
            } else {
                when (rules.mode) {
                    BatchRenameMode.PATTERN ->
                        expandPattern(item, rules, rules.startNumber + index, zone)
                    BatchRenameMode.SEARCH_REPLACE -> searchReplace(item, rules, regex)
                }
            }
        }
        fun key(name: String) = if (caseInsensitiveDuplicates) name.lowercase() else name
        val targets = names.indices.groupBy { parents[it] to key(names[it]) }
        // A name is also taken when another item of the batch keeps it.
        return items.indices.map { index ->
            val newName = names[index]
            val problem = globalProblem ?: problemOf(newName, restrictedCharacters) ?: run {
                val sameTarget = targets.getValue(parents[index] to key(newName))
                // Another item of the batch gets this name or keeps it.
                if (sameTarget.any { it != index } && newName != items[index].name) {
                    BatchRenameProblem.DUPLICATE
                } else {
                    null
                }
            }
            BatchRenamePreview(items[index].name, newName, problem)
        }
    }

    fun problemOf(name: String, restrictedCharacters: Boolean = false): BatchRenameProblem? =
        when {
            name.isEmpty() -> BatchRenameProblem.EMPTY
            name == "." || name == ".." || '/' in name || '\u0000' in name ->
                BatchRenameProblem.INVALID
            restrictedCharacters &&
                (name.any { it in RESTRICTED_CHARACTERS } || name.endsWith('.') ||
                    name.endsWith(' ')) ->
                BatchRenameProblem.INVALID
            name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES -> BatchRenameProblem.TOO_LONG
            else -> null
        }

    /** Every brace must belong to a known placeholder. */
    fun isPatternValid(pattern: String): Boolean {
        val stripped = placeholder.replace(pattern, "")
        return '{' !in stripped && '}' !in stripped
    }

    /** Base name and extension of [item]: folders and dotfiles have no extension. */
    fun splitName(item: BatchRenameItem): Pair<String, String> {
        val name = item.name
        if (item.isDirectory) {
            return name to ""
        }
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) {
            return name to ""
        }
        return name.substring(0, dot) to name.substring(dot + 1)
    }

    private fun expandPattern(
        item: BatchRenameItem,
        rules: BatchRenameRules,
        number: Int,
        zone: ZoneId
    ): String {
        val (baseName, extension) = splitName(item)
        val date = Instant.ofEpochMilli(item.lastModifiedMillis).atZone(zone).format(dateFormatter)
        val result = StringBuilder()
        var position = 0
        for (match in placeholder.findAll(rules.pattern)) {
            result.append(rules.pattern, position, match.range.first)
            val token = match.groupValues[1]
            when {
                token == "name" -> result.append(baseName)
                token == "ext" -> result.append(extension)
                token == "date" -> result.append(date)
                else -> {
                    val width = match.groupValues[2].toIntOrNull() ?: rules.padding
                    result.append(number.toString().padStart(width.coerceIn(0, 20), '0'))
                }
            }
            position = match.range.last + 1
        }
        result.append(rules.pattern, position, rules.pattern.length)
        var name = result.toString()
        // "{name}{n}.{ext}" for a file without extension must not end with a dot.
        if (extension.isEmpty() && name.length > 1 && name.endsWith('.') &&
            rules.pattern.endsWith(".{ext}")
        ) {
            name = name.dropLast(1)
        }
        return name
    }

    private fun searchReplace(item: BatchRenameItem, rules: BatchRenameRules, regex: Regex?): String {
        if (rules.search.isEmpty()) {
            return item.name
        }
        val (baseName, extension) = splitName(item)
        val subject = if (rules.searchFullName) item.name else baseName
        val replaced = if (rules.regex) {
            try {
                regex!!.replace(subject, rules.replacement)
            } catch (e: IllegalArgumentException) {
                // e.g. a reference to a group that does not exist, or a lone '$'.
                return INVALID_REPLACEMENT
            } catch (e: IndexOutOfBoundsException) {
                return INVALID_REPLACEMENT
            }
        } else {
            subject.replace(rules.search, rules.replacement, rules.ignoreCase)
        }
        return if (rules.searchFullName || extension.isEmpty()) {
            replaced
        } else {
            "$replaced.$extension"
        }
    }

    private const val MAX_NAME_BYTES = 255
    private const val RESTRICTED_CHARACTERS = "\\:*?\"<>|"
}
