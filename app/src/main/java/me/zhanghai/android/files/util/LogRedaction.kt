/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.nio.file.FileSystemException as JdkFileSystemException
import java8.nio.file.FileSystemException

/**
 * Strips hosts, share or export names and file paths out of log lines, so logcat does not
 * keep identifying data. Useful text such as an error class or reason is kept.
 */
object LogRedaction {
    const val PLACEHOLDER = "<redacted>"

    fun text(value: String?): String {
        if (value.isNullOrEmpty()) {
            return value ?: ""
        }
        var text: String = value
        for (pattern in PATTERNS) {
            text = pattern.replace(text, PLACEHOLDER)
        }
        return text
    }

    /**
     * The exception chain as one line: class names and reasons, without file, host or
     * share names that [FileSystemException] and similar types would otherwise include.
     */
    fun exceptionText(error: Throwable): String =
        generateSequence(error) { current ->
            current.cause?.takeIf { it !== current }
        }.joinToString(" caused by ") { e ->
            val detail = text(detail(e))
            if (detail.isEmpty()) e.javaClass.simpleName else "${e.javaClass.simpleName}: $detail"
        }

    /**
     * A copy whose messages are redacted, for [android.util.Log] calls that would otherwise
     * print [Throwable.toString] and the cause chain with the original text.
     */
    fun copyForLog(error: Throwable): Throwable = copyForLog(error, mutableSetOf())

    private fun copyForLog(error: Throwable, seen: MutableSet<Throwable>): Throwable {
        if (!seen.add(error)) {
            return RedactedThrowable(error.javaClass.name, "circular cause", null)
        }
        val cause = error.cause?.takeIf { it !== error }?.let { copyForLog(it, seen) }
        val copy = RedactedThrowable(error.javaClass.name, text(detail(error)).ifEmpty { null }, cause)
        copy.stackTrace = error.stackTrace
        for (suppressed in error.suppressed) {
            copy.addSuppressed(copyForLog(suppressed, seen))
        }
        return copy
    }

    private fun detail(error: Throwable): String? = when (error) {
        is FileSystemException -> error.reason
        is JdkFileSystemException -> error.reason
        else -> error.message
    }

    private val PATTERNS = listOf(
        // Messages that quote a path or name.
        Regex(""""[^"]*""""),
        Regex("""'[^']*'"""),
        // The user info of a URL, scheme://user:password@host/..., must go first: the pattern
        // below stops at the ":" and would leave the password behind. The "@" goes with it.
        Regex("""(?<=://)[^\s/@]+@"""),
        // nfs://host/export/x, smb://host/share/x, file://..., content://...
        // Spaces in a file name are kept in the match; a ": " reason after the URI is not.
        Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s:]+(?:[^\S\r\n]+[^\s:]+)*"""),
        // UNC: \\host\share\path
        Regex("""\\\\[^\s]+"""),
        Regex("""\[[0-9A-Fa-f:]+\](?::\d+)?"""),
        Regex("""\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b"""),
        // Absolute Unix paths, including an export: /img-07.jpg, /mnt/user/photos
        Regex("""(?<![A-Za-z0-9_])(/[^\s:]+)"""),
        // host.domain/export or host:port/export. Not I/O or read/write.
        Regex("""\b[\w.-]+\.[\w.-]+(?::\d+)?/[^\s]+"""),
        Regex("""\b[\w.-]+:\d+/[^\s]+"""),
        // Hostnames with a dot, not Java exception names. Also catches a file name with an
        // extension, which is identifying data too.
        Regex("""\b(?![\w.]*Exception\b)[A-Za-z][\w-]*(?:\.[\w-]+)+\b""")
    )
}

/** A [Throwable] whose [toString] uses the original type name and a redacted message. */
internal class RedactedThrowable(
    private val typeName: String,
    message: String?,
    cause: Throwable?
) : Throwable(message, cause) {
    override fun toString(): String {
        val msg = message
        return if (msg.isNullOrEmpty()) typeName else "$typeName: $msg"
    }
}
