/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import net.schmizz.sshj.connection.channel.direct.SessionFactory
import net.schmizz.sshj.sftp.SFTPClient
import java.io.IOException

/**
 * OpenSSH reads the two paths of a symbolic link request the other way round than the SFTP draft,
 * and Dropbear usually runs the SFTP server of OpenSSH.
 */
internal fun hasSwappedSymlinkArguments(serverVersion: String): Boolean =
    serverVersion.contains("OpenSSH", ignoreCase = true) ||
        serverVersion.contains("dropbear", ignoreCase = true)

@Throws(IOException::class)
internal fun newSftpClient(sessionFactory: SessionFactory, serverVersion: String): SFTPClient =
    if (hasSwappedSymlinkArguments(serverVersion)) {
        SwappedSymlinkSftpClient(sessionFactory)
    } else {
        SFTPClient(sessionFactory)
    }

private class SwappedSymlinkSftpClient(
    sessionFactory: SessionFactory
) : SFTPClient(sessionFactory) {
    override fun symlink(linkpath: String, targetpath: String) {
        super.symlink(targetpath, linkpath)
    }
}
