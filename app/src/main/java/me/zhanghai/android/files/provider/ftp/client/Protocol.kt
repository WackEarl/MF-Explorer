/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPSClient
import java.io.IOException
import java.net.Socket

enum class Protocol(val scheme: String, val defaultPort: Int, val createClient: () -> FTPClient) {
    FTP("ftp", FTPClient.DEFAULT_PORT, ::ArgumentCheckingFTPClient),
    FTPS("ftps", FTPSClient.DEFAULT_FTPS_PORT, { ArgumentCheckingFTPSClient(true) }),
    FTPES("ftpes", FTPClient.DEFAULT_PORT, { ArgumentCheckingFTPSClient(false) });

    companion object {
        val SCHEMES = entries.map { it.scheme }

        fun fromScheme(scheme: String): Protocol =
            entries.firstOrNull { it.scheme == scheme } ?: throw IllegalArgumentException(scheme)
    }
}

// Every command with an argument goes through sendCommand(String, String). Commands with a data
// connection are checked before that connection is opened, because it would be left open otherwise.

private class ArgumentCheckingFTPClient : FTPClient() {
    @Throws(IOException::class)
    override fun sendCommand(command: String, args: String?): Int {
        checkCommandArgument(args)
        return super.sendCommand(command, args)
    }

    @Throws(IOException::class)
    override fun _openDataConnection_(command: String, arg: String?): Socket? {
        checkDataCommandArgument(arg)
        return super._openDataConnection_(command, arg)
    }
}

private class ArgumentCheckingFTPSClient(isImplicit: Boolean) : FTPSClient(isImplicit) {
    @Throws(IOException::class)
    override fun sendCommand(command: String, args: String?): Int {
        checkCommandArgument(args)
        return super.sendCommand(command, args)
    }

    @Throws(IOException::class)
    override fun _openDataConnection_(command: String, arg: String?): Socket? {
        checkDataCommandArgument(arg)
        return super._openDataConnection_(command, arg)
    }
}

private const val UNSUPPORTED_ARGUMENT_CHARACTERS = "\r\n\u0000"

@Throws(InvalidCommandArgumentException::class)
private fun checkCommandArgument(argument: String?) {
    if (argument.orEmpty().any { it in UNSUPPORTED_ARGUMENT_CHARACTERS }) {
        throw InvalidCommandArgumentException()
    }
}

@Throws(InvalidCommandArgumentException::class)
private fun FTPClient.checkDataCommandArgument(argument: String?) {
    try {
        checkCommandArgument(argument)
    } catch (e: InvalidCommandArgumentException) {
        // The offset is only meant for this command, but it is kept until a command uses it.
        restartOffset = 0
        throw e
    }
}
