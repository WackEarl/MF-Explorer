/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.file.AccessDeniedException
import java8.nio.file.DirectoryNotEmptyException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.FileSystemLoopException
import java8.nio.file.NoSuchFileException
import java8.nio.file.NotDirectoryException
import me.zhanghai.android.files.provider.common.InvalidFileNameException
import me.zhanghai.android.files.provider.common.IsDirectoryException
import me.zhanghai.android.files.provider.common.ReadOnlyFileSystemException
import net.schmizz.sshj.sftp.Response.StatusCode
import net.schmizz.sshj.sftp.SFTPException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.IOException

class SftpClientPartsTest {
    private fun map(code: StatusCode): FileSystemException =
        ClientException(SFTPException(code, code.name)).toFileSystemException("file")

    @Test
    fun statusCodesMapToFileSystemExceptions() {
        val expected = mapOf(
            StatusCode.NO_SUCH_FILE to NoSuchFileException::class.java,
            StatusCode.NO_SUCH_PATH to NoSuchFileException::class.java,
            StatusCode.DELETE_PENDING to NoSuchFileException::class.java,
            StatusCode.PERMISSION_DENIED to AccessDeniedException::class.java,
            StatusCode.CANNOT_DELETE to AccessDeniedException::class.java,
            StatusCode.FILE_ALREADY_EXISTS to FileAlreadyExistsException::class.java,
            StatusCode.WRITE_PROTECT to ReadOnlyFileSystemException::class.java,
            StatusCode.DIR_NOT_EMPTY to DirectoryNotEmptyException::class.java,
            StatusCode.NOT_A_DIRECTORY to NotDirectoryException::class.java,
            StatusCode.INVALID_FILENAME to InvalidFileNameException::class.java,
            StatusCode.LINK_LOOP to FileSystemLoopException::class.java,
            StatusCode.FILE_IS_A_DIRECTORY to IsDirectoryException::class.java,
            StatusCode.FAILURE to FileSystemException::class.java
        )
        for ((code, type) in expected) {
            assertEquals(code.name, type, map(code).javaClass)
        }
    }

    @Test
    fun aNonSftpFailureIsAPlainFileSystemExceptionWithItsCause() {
        val failure = ClientException(IOException("Connection reset"))
        val mapped = failure.toFileSystemException("file", "other")

        assertEquals(FileSystemException::class.java, mapped.javaClass)
        assertEquals("other", mapped.otherFile)
        assertSame(failure, mapped.cause)
    }

    @Test
    fun theAuthorityLeavesOutTheDefaultPortAndAnEmptyUser() {
        assertEquals("nas.example", Authority("nas.example", 22, "").toString())
        assertEquals("user@nas.example:2222", Authority("nas.example", 2222, "user").toString())
    }
}
