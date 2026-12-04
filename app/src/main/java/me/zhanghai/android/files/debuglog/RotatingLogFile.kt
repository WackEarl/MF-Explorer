/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.debuglog

import java.io.File
import java.io.FileOutputStream

/**
 * A log file that rotates: once [file] would grow beyond [maxBytes], it becomes `<name>.1` and a
 * new [file] is started. Only one rotated file is kept, so the log never uses more than about
 * twice [maxBytes].
 */
internal class RotatingLogFile(
    val file: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES
) {
    val rotatedFile: File = File(file.parentFile, file.name + ".1")

    private val lock = Any()

    /** Appends [line] and a line break. */
    fun append(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            file.parentFile?.mkdirs()
            if (file.length() > 0 && file.length() + bytes.size > maxBytes) {
                rotatedFile.delete()
                if (!file.renameTo(rotatedFile)) {
                    // Without this the file would keep growing past the limit.
                    file.delete()
                }
            }
            FileOutputStream(file, true).use { it.write(bytes) }
        }
    }

    /** The log files that exist, oldest first. */
    fun files(): List<File> = synchronized(lock) {
        listOf(rotatedFile, file).filter { it.isFile && it.length() > 0 }
    }

    fun clear() {
        synchronized(lock) {
            file.delete()
            rotatedFile.delete()
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 1024L * 1024L
    }
}
