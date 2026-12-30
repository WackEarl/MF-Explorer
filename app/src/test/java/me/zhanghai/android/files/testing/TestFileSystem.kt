/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.testing

import android.os.Bundle
import android.os.Parcelable
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessMode
import java8.nio.file.CopyOption
import java8.nio.file.DirectoryStream
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileStore
import java8.nio.file.FileSystem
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
import me.zhanghai.android.files.provider.common.PosixFileAttributeView
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.PosixFileModeBit
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.provider.common.PosixGroup
import me.zhanghai.android.files.provider.common.PosixUser
import me.zhanghai.android.files.provider.common.RecursiveDeleteProvider
import me.zhanghai.android.files.provider.common.Searchable
import me.zhanghai.android.files.provider.common.WalkFileTreeSearchable
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.common.withValidEntryNames
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI

/**
 * A writable file tree in memory for tests, addressed through the same java8.nio calls the app
 * uses. Each instance has its own provider, so paths of two instances count as foreign to each
 * other. Failures can be injected to simulate a copy or a rename that breaks.
 */
class TestFileSystem(private val scheme: String) : FileSystem(), ByteStringListPathCreator {
    private class Node(var bytes: ByteArray = ByteArray(0), val isDirectory: Boolean = false) {
        var lastModifiedTime: FileTime = FileTime.fromMillis(0)
    }

    private val nodes = linkedMapOf<String, Node>("/" to Node(isDirectory = true))
    private val provider = TestFileSystemProvider(this)

    /** Called for every chunk read from a file; may throw to break the read midway. */
    var onRead: ((path: String, bytesReadSoFar: Long) -> Unit)? = null

    /** Called before a move; may throw to break the rename. */
    var onMove: ((source: String, target: String) -> Unit)? = null

    /** Called for every chunk written to a file; may throw to break the write midway. */
    var onWrite: ((path: String) -> Unit)? = null

    /** Called before an output stream is closed; may throw to break the close. */
    var onClose: ((path: String) -> Unit)? = null

    /** Called before an output stream is opened; may throw to break creating or opening. */
    var onOpenOutput: ((path: String, options: Set<OpenOption>) -> Unit)? = null

    /** Paths that are symbolic links when links are not followed. */
    val symbolicLinks = mutableSetOf<String>()

    /** Owner and mode by path. Setting this makes the attributes POSIX ones. */
    var posix: TestPosix? = null

    /** Called before a delete; may throw to break the delete. */
    var onDelete: ((path: String) -> Unit)? = null

    /** Whether a move may replace an existing target, as POSIX rename does. */
    var moveReplacesExisting = true

    /** Whether deleting a directory deletes its content too, as WebDAV and some documents do. */
    var deletesRecursively = false

    /** Names a listing returns in addition to the real children, by the path of the directory. */
    val listedNames = mutableMapOf<String, List<String>>()

    /** Whether a listing checks the names of its entries, as the network providers do. */
    var checksEntryNames = false

    /** Called before a directory is listed; may block or throw to break the listing. */
    var onList: ((path: String) -> Unit)? = null

    /** Called before each entry of a listing is returned; may throw to break it midway. */
    var onListEntry: ((path: String) -> Unit)? = null

    /** Number of listings which were opened and not closed yet. */
    var openListings = 0
        private set

    /** Called before attributes are read; may block or throw to break the lookup. */
    var onReadAttributes: ((path: String) -> Unit)? = null

    /** Sizes reported instead of the real ones, by path, as for a file which is changing. */
    val reportedSizes = mutableMapOf<String, Long>()

    /** Ordered log of the operations that changed the tree, e.g. "delete /dir/file.txt". */
    val operations = mutableListOf<String>()

    fun file(path: String, content: String): Path = file(path, content.toByteArray())

    fun file(path: String, content: ByteArray): Path {
        nodes[path] = Node(content)
        return path(path)
    }

    fun directory(path: String): Path {
        nodes[path] = Node(isDirectory = true)
        return path(path)
    }

    fun path(path: String): TestPath = TestPath(this, path.toByteString())

    fun exists(path: String): Boolean = path in nodes

    fun content(path: String): String? = nodes[path]?.bytes?.toString(Charsets.UTF_8)

    fun files(): List<String> = nodes.keys.toList()

    private fun key(path: Path): String = path.toString()

    private fun node(path: Path): Node = nodes[key(path)] ?: throw NoSuchFileException(key(path))

    private inner class TestFileSystemProvider(
        private val fileSystem: TestFileSystem
    ) : FileSystemProvider(), Searchable, RecursiveDeleteProvider {
        override val deletesRecursively: Boolean
            get() = this@TestFileSystem.deletesRecursively

        override fun search(
            directory: Path,
            query: String,
            intervalMillis: Long,
            listener: (List<Path>) -> Unit
        ) = WalkFileTreeSearchable.search(directory, query, intervalMillis, listener)

        override fun getScheme(): String = this@TestFileSystem.scheme

        override fun newFileSystem(uri: URI, env: Map<String, *>): FileSystem = unsupported()

        override fun getFileSystem(uri: URI): FileSystem = fileSystem

        override fun getPath(uri: URI): Path = fileSystem.path(uri.path)

        override fun newInputStream(path: Path, vararg options: OpenOption): InputStream {
            val bytes = node(path).bytes
            return object : InputStream() {
                private var position = 0

                override fun read(): Int {
                    val buffer = ByteArray(1)
                    return if (read(buffer, 0, 1) < 0) -1 else buffer[0].toInt() and 0xFF
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    onRead?.invoke(key(path), position.toLong())
                    if (position >= bytes.size) {
                        return -1
                    }
                    val count = minOf(len, bytes.size - position, 4096)
                    System.arraycopy(bytes, position, b, off, count)
                    position += count
                    return count
                }
            }
        }

        override fun newOutputStream(path: Path, vararg options: OpenOption): OutputStream {
            val optionsSet = options.toSet()
            val k = key(path)
            if (StandardOpenOption.CREATE_NEW in optionsSet && k in nodes) {
                throw FileAlreadyExistsException(k)
            }
            onOpenOutput?.invoke(k, optionsSet)
            val node = nodes[k] ?: Node().also {
                nodes[k] = it
                operations += "create $k"
            }
            val initial = if (StandardOpenOption.APPEND in optionsSet) node.bytes else ByteArray(0)
            return object : ByteArrayOutputStream() {
                init {
                    // Not through write(), which tells onWrite.
                    super.write(initial, 0, initial.size)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    onWrite?.invoke(k)
                    super.write(b, off, len)
                }

                override fun close() {
                    super.close()
                    node.bytes = toByteArray()
                    onClose?.invoke(k)
                }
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
            val dirKey = key(directory).trimEnd('/')
            onList?.invoke(dirKey)
            val dirNode = node(directory)
            if (!dirNode.isDirectory) {
                throw IOException("Not a directory: $directory")
            }
            val prefix = if (dirKey.isEmpty()) "/" else "$dirKey/"
            val children = nodes.keys
                .filter { k ->
                    k != "/" && k.startsWith(prefix) && '/' !in k.removePrefix(prefix)
                }
                .map { it.removePrefix(prefix).toByteString() }
                .plus(listedNames[key(directory)].orEmpty().map { it.toByteString() })
                .asSequence()
                .let { names ->
                    if (checksEntryNames) {
                        names.withValidEntryNames(directory as TestPath) { it }
                    } else {
                        names
                    }
                }
                .map { (directory as TestPath).resolve(it) }
                .filter { filter.accept(it) }
                .toList()
            openListings++
            return object : DirectoryStream<Path> {
                override fun iterator(): MutableIterator<Path> {
                    val entries = children.toMutableList().iterator()
                    return object : MutableIterator<Path> by entries {
                        override fun next(): Path {
                            onListEntry?.invoke(dirKey)
                            return entries.next()
                        }
                    }
                }

                override fun close() {
                    openListings--
                }
            }
        }

        override fun createDirectory(directory: Path, vararg attributes: FileAttribute<*>) {
            val k = key(directory)
            if (k in nodes) {
                throw FileAlreadyExistsException(k)
            }
            nodes[k] = Node(isDirectory = true)
            operations += "mkdir $k"
        }

        override fun delete(path: Path) {
            val k = key(path)
            onDelete?.invoke(k)
            if (nodes.remove(k) == null) {
                throw NoSuchFileException(k)
            }
            if (deletesRecursively) {
                nodes.keys.removeAll { it.startsWith("$k/") }
            }
            operations += "delete $k"
        }

        override fun copy(source: Path, target: Path, vararg options: CopyOption) {
            val s = key(source)
            val t = key(target)
            operations += "copy $s -> $t"
            val srcNode = node(source)
            if (t in nodes && StandardCopyOption.REPLACE_EXISTING !in options) {
                throw FileAlreadyExistsException(s, t, null)
            }
            val copied = if (srcNode.isDirectory) {
                Node(isDirectory = true)
            } else {
                Node(bytes = srcNode.bytes.copyOf(), isDirectory = false)
            }
            if (StandardCopyOption.COPY_ATTRIBUTES in options) {
                copied.lastModifiedTime = srcNode.lastModifiedTime
            }
            nodes[t] = copied
        }

        override fun move(source: Path, target: Path, vararg options: CopyOption) {
            val s = key(source)
            val t = key(target)
            operations += "move $s -> $t"
            onMove?.invoke(s, t)
            val node = node(source)
            if (t in nodes && StandardCopyOption.REPLACE_EXISTING !in options) {
                throw FileAlreadyExistsException(s, t, null)
            }
            if (t in nodes && !moveReplacesExisting) {
                throw FileAlreadyExistsException(s, t, null)
            }
            nodes.remove(s)
            nodes[t] = node
            posix?.let { posix ->
                posix.modes.remove(s)?.let { posix.modes[t] = it }
                posix.owners.remove(s)?.let { posix.owners[t] = it }
            }
        }

        override fun isSameFile(path: Path, path2: Path): Boolean = key(path) == key(path2)

        override fun isHidden(path: Path): Boolean = false

        override fun getFileStore(path: Path): FileStore = unsupported()

        override fun checkAccess(path: Path, vararg modes: AccessMode) {
            node(path)
        }

        override fun <V : FileAttributeView> getFileAttributeView(
            path: Path,
            type: Class<V>,
            vararg options: LinkOption
        ): V? {
            val posix = this@TestFileSystem.posix
            @Suppress("UNCHECKED_CAST")
            return when {
                type == PosixFileAttributeView::class.java ->
                    posix?.view(key(path)) { attributes(node(path)) }
                type == BasicFileAttributeView::class.java -> basicView(path)
                else -> null
            } as V?
        }

        private fun basicView(path: Path): BasicFileAttributeView =
            object : BasicFileAttributeView {
                override fun name(): String = "basic"

                override fun readAttributes(): BasicFileAttributes = attributes(node(path))

                override fun setTimes(
                    lastModifiedTime: FileTime?,
                    lastAccessTime: FileTime?,
                    createTime: FileTime?
                ) {
                    if (lastModifiedTime != null) {
                        node(path).lastModifiedTime = lastModifiedTime
                    }
                }
            }

        override fun <A : BasicFileAttributes> readAttributes(
            path: Path,
            type: Class<A>,
            vararg options: LinkOption
        ): A {
            onReadAttributes?.invoke(key(path))
            val k = key(path)
            val basic = attributes(node(path), LinkOption.NOFOLLOW_LINKS in options &&
                k in symbolicLinks)
            @Suppress("UNCHECKED_CAST")
            return (posix?.attributes(k, basic) ?: basic) as A
        }

        override fun readAttributes(
            path: Path,
            attributes: String,
            vararg options: LinkOption
        ): Map<String, Any> = unsupported()

        override fun setAttribute(
            path: Path,
            attribute: String,
            value: Any,
            vararg options: LinkOption
        ) = unsupported()
    }

    private fun attributes(node: Node, isLink: Boolean = false): BasicFileAttributes =
        object : BasicFileAttributes {
            override fun lastModifiedTime(): FileTime = node.lastModifiedTime
            override fun lastAccessTime(): FileTime = node.lastModifiedTime
            override fun creationTime(): FileTime = node.lastModifiedTime
            override fun isRegularFile(): Boolean = !node.isDirectory && !isLink
            override fun isDirectory(): Boolean = node.isDirectory
            override fun isSymbolicLink(): Boolean = isLink
            override fun isOther(): Boolean = false
            override fun size(): Long =
                reportedSizes[nodes.entries.first { it.value === node }.key]
                    ?: node.bytes.size.toLong()
            override fun fileKey(): Any? = null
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
        TestPath(this, first)

    override fun getPathMatcher(syntaxAndPattern: String): PathMatcher = unsupported()
    override fun getUserPrincipalLookupService(): UserPrincipalLookupService = unsupported()
    override fun newWatchService(): WatchService = unsupported()
}

class TestPath : ByteStringListPath<TestPath> {
    private val fileSystem: TestFileSystem

    constructor(fileSystem: TestFileSystem, path: ByteString) : super(SEPARATOR, path) {
        this.fileSystem = fileSystem
    }

    private constructor(
        fileSystem: TestFileSystem,
        absolute: Boolean,
        segments: List<ByteString>
    ) : super(SEPARATOR, absolute, segments) {
        this.fileSystem = fileSystem
    }

    override fun isPathAbsolute(path: ByteString): Boolean =
        path.isNotEmpty() && path[0] == SEPARATOR

    override fun createPath(path: ByteString): TestPath = TestPath(fileSystem, path)

    override fun createPath(absolute: Boolean, segments: List<ByteString>): TestPath =
        TestPath(fileSystem, absolute, segments)

    override val defaultDirectory: TestPath
        get() = fileSystem.path("/")

    override fun getFileSystem(): FileSystem = fileSystem

    override fun getRoot(): TestPath? = if (isAbsolute) fileSystem.path("/") else null

    override fun toRealPath(vararg options: LinkOption): TestPath =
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

/** In-memory owners and modes. Files that are not listed get the defaults of a new file. */
class TestPosix(private val newOwner: Int = 1000) {
    val owners = mutableMapOf<String, Int>()
    val modes = mutableMapOf<String, Set<PosixFileModeBit>>()

    fun mode(path: String): Set<PosixFileModeBit> =
        modes[path] ?: setOf(PosixFileModeBit.OWNER_READ, PosixFileModeBit.OWNER_WRITE,
            PosixFileModeBit.GROUP_READ, PosixFileModeBit.OTHERS_READ)

    internal fun attributes(path: String, basic: BasicFileAttributes): PosixFileAttributes =
        object : PosixFileAttributes, BasicFileAttributes by basic {
            override fun type(): PosixFileType =
                when {
                    basic.isSymbolicLink -> PosixFileType.SYMBOLIC_LINK
                    basic.isDirectory -> PosixFileType.DIRECTORY
                    else -> PosixFileType.REGULAR_FILE
                }

            override fun isRegularFile(): Boolean = basic.isRegularFile
            override fun isDirectory(): Boolean = basic.isDirectory
            override fun isSymbolicLink(): Boolean = basic.isSymbolicLink
            override fun isOther(): Boolean = false
            override fun fileKey(): Parcelable = Bundle()
            override fun owner(): PosixUser = PosixUser(owners[path] ?: newOwner, null)
            override fun group(): PosixGroup = PosixGroup(owners[path] ?: newOwner, null)
            override fun mode(): Set<PosixFileModeBit> = this@TestPosix.mode(path)
            override fun seLinuxContext(): ByteString? = null
        }

    internal fun view(path: String, basic: () -> BasicFileAttributes): PosixFileAttributeView =
        object : PosixFileAttributeView {
            override fun name(): String = "posix"
            override fun readAttributes(): PosixFileAttributes = attributes(path, basic())
            override fun setTimes(
                lastModifiedTime: FileTime?,
                lastAccessTime: FileTime?,
                createTime: FileTime?
            ) = unsupported()
            override fun setOwner(owner: PosixUser) = unsupported()
            override fun setGroup(group: PosixGroup) = unsupported()
            override fun setMode(mode: Set<PosixFileModeBit>) {
                modes[path] = mode
            }
            override fun setSeLinuxContext(context: ByteString) = unsupported()
            override fun restoreSeLinuxContext() = unsupported()
        }
}

private fun unsupported(): Nothing = throw UnsupportedOperationException()
