/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java8.nio.channels.SeekableByteChannel
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.readSymbolicLinkByteString
import me.zhanghai.android.files.provider.common.size
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class ArchiveWriter @Throws(IOException::class) constructor(
    channel: SeekableByteChannel,
    format: Int,
    filter: Int,
    password: String?
) : Closeable {
    private val archive = WriteArchive(channel, format, filter, password)

    @Throws(IOException::class)
    fun write(file: Path, entryName: Path, intervalMillis: Long, listener: ((Long) -> Unit)?) {
        val name = entryName.toString()
        val lastModifiedTime = file.getLastModifiedTime(LinkOption.NOFOLLOW_LINKS)
        val lastAccessTime = null
        val creationTime = null
        val attributes = file.readAttributes(
            BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
        )
        val type = when {
            attributes is PosixFileAttributes -> attributes.type()
            attributes.isDirectory -> PosixFileType.DIRECTORY
            attributes.isSymbolicLink -> PosixFileType.SYMBOLIC_LINK
            else -> PosixFileType.REGULAR_FILE
        }
        var size = file.size(LinkOption.NOFOLLOW_LINKS)
        val posixAttributes = attributes as? PosixFileAttributes
        val owner = posixAttributes?.owner()
        val group = posixAttributes?.group()
        val mode = posixAttributes?.mode() ?: when {
            attributes.isDirectory -> PosixFileMode.DIRECTORY_DEFAULT
            attributes.isSymbolicLink -> PosixFileMode.SYMBOLIC_LINK_DEFAULT
            else -> PosixFileMode.FILE_DEFAULT
        }
        val symbolicLinkTarget = if (attributes.isSymbolicLink) {
            file.readSymbolicLinkByteString().toString()
        } else {
            null
        }
        // Some providers report 0 for a size they don't know.
        val contentCopy = copyUnsizedContent(file, type, size)
        try {
            if (contentCopy != null) {
                size = contentCopy.length()
            }
            archive.Entry(
                name, lastModifiedTime, lastAccessTime, creationTime, type, size, owner, group,
                mode, symbolicLinkTarget
            ).use { archive.writeEntry(it) }
            if (type == PosixFileType.REGULAR_FILE) {
                val inputStream = contentCopy?.inputStream()
                    ?: file.newInputStream(LinkOption.NOFOLLOW_LINKS)
                writeContent(inputStream, size, intervalMillis, listener)
            } else {
                listener?.invoke(attributes.size())
            }
        } finally {
            contentCopy?.delete()
        }
    }

    @Throws(IOException::class)
    private fun writeContent(
        inputStream: InputStream,
        size: Long,
        intervalMillis: Long,
        listener: ((Long) -> Unit)?
    ) {
        var writtenSize = 0L
        inputStream.use {
            val outputStream = CountingOutputStream(archive.newDataOutputStream()) { count ->
                writtenSize += count
            }
            it.copyTo(outputStream, intervalMillis, listener)
        }
        // libarchive would silently pad the missing bytes.
        if (writtenSize < size) {
            throw IOException(WriteArchive.FILE_CHANGED_MESSAGE)
        }
    }

    /**
     * Returns a temporary copy of the content of a file which is reported as empty but isn't, or
     * null if the file can be read directly.
     */
    @Throws(IOException::class)
    private fun copyUnsizedContent(file: Path, type: PosixFileType, size: Long): File? {
        if (type != PosixFileType.REGULAR_FILE || size != 0L) {
            return null
        }
        return file.newInputStream(LinkOption.NOFOLLOW_LINKS).use { inputStream ->
            val firstByte = inputStream.read()
            if (firstByte == -1) null else copyToTempFile(firstByte, inputStream)
        }
    }

    @Throws(IOException::class)
    private fun copyToTempFile(firstByte: Int, inputStream: InputStream): File {
        val copy = File.createTempFile("archive-content", null)
        var successful = false
        try {
            copy.outputStream().use { outputStream ->
                outputStream.write(firstByte)
                inputStream.copyTo(outputStream, 0L, null)
            }
            successful = true
            return copy
        } finally {
            if (!successful) {
                copy.delete()
            }
        }
    }

    private class CountingOutputStream(
        private val outputStream: OutputStream,
        private val onWritten: (Int) -> Unit
    ) : OutputStream() {
        override fun write(b: Int) {
            outputStream.write(b)
            onWritten(1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            outputStream.write(b, off, len)
            onWritten(len)
        }
    }

    @Throws(IOException::class)
    override fun close() {
        archive.close()
    }
}
