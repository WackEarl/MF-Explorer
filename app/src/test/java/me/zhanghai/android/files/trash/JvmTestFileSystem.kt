/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AccessDeniedException
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessMode
import java8.nio.file.CopyOption
import java8.nio.file.DirectoryStream
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.PathMatcher
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.WatchEvent
import java8.nio.file.WatchKey
import java8.nio.file.WatchService
import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileAttribute
import java8.nio.file.attribute.FileAttributeView
import java8.nio.file.attribute.FileTime
import java8.nio.file.attribute.UserPrincipalLookupService
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.common.ByteStringListPathCreator
import me.zhanghai.android.files.provider.common.PathListDirectoryStream
import me.zhanghai.android.files.provider.common.toByteString

/**
 * java8 paths backed by a real folder of the JVM, so that renames, folder moves and read-only
 * folders behave like on a device. The native syscalls of the Linux provider are not available
 * in unit tests.
 */
class JvmTestFileSystem(
    private val base: File,
    private val schemeName: String = "jvmtest",
    /** Fixes the order of directory listings, which is unspecified on a real file system. */
    private val listingOrder: Comparator<File>? = null
) :
    FileSystem(), ByteStringListPathCreator {
    private val provider = Provider()

    /** When set, writing a trash metadata file fails, as if the storage were full. */
    var failMetadataWrites = false

    /**
     * For every move into the trash: whether the metadata of that entry was already written
     * when the item was moved.
     */
    val metadataWrittenBeforeMove = mutableListOf<Boolean>()

    fun path(path: String): Path = JvmTestPath(this, path.toByteString())

    private fun real(path: Path): File = File(base, path.toString().trimStart('/'))

    private inner class Provider : FileSystemProvider() {
        override fun getScheme(): String = schemeName

        override fun newFileSystem(uri: java.net.URI, env: Map<String, *>): FileSystem = unsupported()

        override fun getFileSystem(uri: java.net.URI): FileSystem = this@JvmTestFileSystem

        override fun getPath(uri: java.net.URI): Path = path(uri.path)

        override fun newInputStream(path: Path, vararg options: OpenOption): InputStream {
            val file = real(path)
            if (!file.exists()) throw NoSuchFileException(path.toString())
            return file.inputStream()
        }

        override fun newOutputStream(path: Path, vararg options: OpenOption): OutputStream {
            val file = real(path)
            if (failMetadataWrites && file.name == ".trashinfo.json") {
                throw IOException("No space left for " + path)
            }
            val optionsSet = options.toSet()
            if (file.exists() && StandardOpenOption.CREATE_NEW in optionsSet) {
                throw FileAlreadyExistsException(path.toString())
            }
            if (!file.exists() && !file.parentFile!!.canWrite()) {
                throw AccessDeniedException(path.toString())
            }
            return if (StandardOpenOption.APPEND in optionsSet) {
                java.io.FileOutputStream(file, true)
            } else {
                file.outputStream()
            }
        }

        override fun newByteChannel(
            path: Path,
            options: Set<OpenOption>,
            vararg attributes: FileAttribute<*>
        ): SeekableByteChannel = unsupported()

        override fun newDirectoryStream(
            directory: Path,
            filter: DirectoryStream.Filter<in Path>
        ): DirectoryStream<Path> {
            val file = real(directory)
            val listed = file.listFiles() ?: throw NoSuchFileException(directory.toString())
            val children = listingOrder?.let { listed.sortedWith(it) } ?: listed.toList()
            return PathListDirectoryStream(
                children.map { directory.resolve(it.name) }, filter
            )
        }

        override fun createDirectory(directory: Path, vararg attributes: FileAttribute<*>) {
            val file = real(directory)
            if (file.exists()) throw FileAlreadyExistsException(directory.toString())
            if (!file.parentFile!!.canWrite()) throw AccessDeniedException(directory.toString())
            if (!file.mkdir()) throw IOException("Cannot create $directory")
        }

        override fun delete(path: Path) {
            val file = real(path)
            if (!file.exists()) throw NoSuchFileException(path.toString())
            if (!file.parentFile!!.canWrite() || !file.delete()) {
                throw AccessDeniedException(path.toString())
            }
        }

        override fun copy(source: Path, target: Path, vararg options: CopyOption) = unsupported()

        override fun move(source: Path, target: Path, vararg options: CopyOption) {
            val s = real(source)
            val t = real(target)
            // Old layout: <trash>/<id>/<name>. New layout: <trash>/<id>/item/<name>.
            val container = t.parentFile?.let {
                if (it.name == "item") it.parentFile else it
            }
            if (container?.parentFile?.name == ".mfexplorer-trash") {
                metadataWrittenBeforeMove += File(container, ".trashinfo.json").isFile
            }
            if (!s.exists()) throw NoSuchFileException(source.toString())
            if (t.exists() && StandardCopyOption.REPLACE_EXISTING !in options) {
                throw FileAlreadyExistsException(source.toString(), target.toString(), null)
            }
            if (!s.parentFile!!.canWrite() || !t.parentFile!!.canWrite()) {
                throw AccessDeniedException(source.toString())
            }
            if (t.exists() && !t.delete()) throw IOException("Cannot replace $target")
            if (!s.renameTo(t)) throw IOException("Cannot move $source")
        }

        override fun isSameFile(path: Path, path2: Path): Boolean = real(path) == real(path2)

        override fun isHidden(path: Path): Boolean = real(path).name.startsWith(".")

        override fun getFileStore(path: Path): FileStore = unsupported()

        override fun checkAccess(path: Path, vararg modes: AccessMode) {
            val file = real(path)
            if (!file.exists() && !isSymbolicLink(file)) throw NoSuchFileException(path.toString())
            if (AccessMode.WRITE in modes && !file.canWrite()) {
                throw AccessDeniedException(path.toString())
            }
        }

        override fun <V : FileAttributeView> getFileAttributeView(
            path: Path,
            type: Class<V>,
            vararg options: LinkOption
        ): V? {
            if (type == BasicFileAttributeView::class.java) {
                @Suppress("UNCHECKED_CAST")
                return object : BasicFileAttributeView {
                    override fun name(): String = "basic"
                    override fun readAttributes(): BasicFileAttributes =
                        attributes(real(path), path)
                    override fun setTimes(
                        lastModifiedTime: FileTime?,
                        lastAccessTime: FileTime?,
                        createTime: FileTime?
                    ) {}
                } as V
            }
            return null
        }

        override fun <A : BasicFileAttributes> readAttributes(
            path: Path,
            type: Class<A>,
            vararg options: LinkOption
        ): A {
            @Suppress("UNCHECKED_CAST")
            return attributes(real(path), path, options) as A
        }

        override fun readAttributes(
            path: Path,
            attributes: String,
            vararg options: LinkOption
        ): Map<String, Any> = unsupported()

        override fun readSymbolicLink(link: Path): Path {
            val target = java.nio.file.Files.readSymbolicLink(real(link).toPath()).toString()
            return if (target.startsWith("/")) {
                link.fileSystem.getPath(target)
            } else {
                (link.parent ?: link).resolve(target).normalize()
            }
        }

        override fun setAttribute(path: Path, attribute: String, value: Any, vararg options: LinkOption) =
            unsupported()
    }

    private fun isSymbolicLink(file: File): Boolean =
        java.nio.file.Files.isSymbolicLink(file.toPath())

    private fun attributes(
        file: File,
        path: Path,
        options: Array<out LinkOption> = emptyArray()
    ): BasicFileAttributes {
        val noFollow = LinkOption.NOFOLLOW_LINKS in options
        val link = isSymbolicLink(file)
        if (!file.exists() && !link) {
            // Like lstat on a device: a folder that cannot be searched hides its children
            // with EACCES, not with ENOENT. File.exists() cannot tell the two apart.
            var ancestor = file.parentFile
            while (ancestor != null && !ancestor.exists()) {
                ancestor = ancestor.parentFile
            }
            if (ancestor != null && (!ancestor.canExecute() || !ancestor.canRead() &&
                    ancestor.list() == null)) {
                throw AccessDeniedException(path.toString())
            }
            throw NoSuchFileException(path.toString())
        }
        return object : BasicFileAttributes {
            override fun lastModifiedTime(): FileTime = FileTime.fromMillis(file.lastModified())
            override fun lastAccessTime(): FileTime = lastModifiedTime()
            override fun creationTime(): FileTime = lastModifiedTime()
            override fun isRegularFile(): Boolean = if (noFollow && link) false else file.isFile
            override fun isDirectory(): Boolean = if (noFollow && link) false else file.isDirectory
            override fun isSymbolicLink(): Boolean = noFollow && link
            override fun isOther(): Boolean = false
            override fun size(): Long = file.length()
            override fun fileKey(): Any? = null
        }
    }

    override fun provider(): FileSystemProvider = provider
    override fun close() {}
    override fun isOpen(): Boolean = true
    override fun isReadOnly(): Boolean = false
    override fun getSeparator(): String = "/"
    override fun getRootDirectories(): Iterable<Path> = listOf(path("/"))
    override fun getFileStores(): Iterable<FileStore> = unsupported()
    override fun supportedFileAttributeViews(): Set<String> = setOf("basic")
    override fun getPath(first: String, vararg more: String): Path =
        path((listOf(first) + more).joinToString("/"))

    override fun getPath(first: ByteString, vararg more: ByteString): ByteStringListPath<*> =
        JvmTestPath(this, first)

    override fun getPathMatcher(syntaxAndPattern: String): PathMatcher = unsupported()
    override fun getUserPrincipalLookupService(): UserPrincipalLookupService = unsupported()
    override fun newWatchService(): WatchService = unsupported()
}

class JvmTestPath : ByteStringListPath<JvmTestPath> {
    private val fileSystem: JvmTestFileSystem

    constructor(fileSystem: JvmTestFileSystem, path: ByteString) : super(SEPARATOR, path) {
        this.fileSystem = fileSystem
    }

    private constructor(
        fileSystem: JvmTestFileSystem,
        absolute: Boolean,
        segments: List<ByteString>
    ) : super(SEPARATOR, absolute, segments) {
        this.fileSystem = fileSystem
    }

    override fun isPathAbsolute(path: ByteString): Boolean =
        path.isNotEmpty() && path[0] == SEPARATOR

    override fun createPath(path: ByteString): JvmTestPath = JvmTestPath(fileSystem, path)

    override fun createPath(absolute: Boolean, segments: List<ByteString>): JvmTestPath =
        JvmTestPath(fileSystem, absolute, segments)

    override val defaultDirectory: JvmTestPath
        get() = fileSystem.path("/") as JvmTestPath

    override fun getFileSystem(): FileSystem = fileSystem

    override fun getRoot(): JvmTestPath? = if (isAbsolute) fileSystem.path("/") as JvmTestPath else null

    override fun toRealPath(vararg options: LinkOption): JvmTestPath =
        throw UnsupportedOperationException()

    override fun toFile(): File = throw UnsupportedOperationException()

    override fun register(
        watcher: WatchService,
        events: Array<WatchEvent.Kind<*>>,
        vararg modifiers: WatchEvent.Modifier
    ): WatchKey = throw UnsupportedOperationException()

    companion object {
        private const val SEPARATOR = '/'.code.toByte()
    }
}

private fun unsupported(): Nothing = throw UnsupportedOperationException()
