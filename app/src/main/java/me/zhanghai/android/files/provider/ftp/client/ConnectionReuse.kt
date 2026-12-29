/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

// The exception belongs to the rule below, so the file is named after the rule.
@file:Suppress("MatchingDeclarationName")

package me.zhanghai.android.files.provider.ftp.client

import me.zhanghai.android.files.util.logFailure
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPCmd
import java.io.IOException

/** The server does not offer a command, so it was not sent. */
internal class MissingFeatureException(feature: FTPCmd) :
    IOException("Missing feature ${feature.command}")

/**
 * Runs [block] and disconnects if it fails while a reply may still be outstanding, which would
 * otherwise be taken for the reply to the next command. The client is only known to be in sync
 * after a reply that was read or a command that was never sent.
 */
internal inline fun <R> FTPClient.disconnectUnlessInSync(block: () -> R): R =
    runCatching(block).getOrElse {
        if (!it.leavesClientInSync()) {
            disconnectLostSync()
        }
        throw it
    }

internal fun Throwable.leavesClientInSync(): Boolean =
    this is NegativeReplyCodeException || this is InvalidCommandArgumentException ||
        this is MissingFeatureException

/** Without logging out, which would wait for a reply from a server that may have stopped. */
internal fun FTPClient.disconnectLostSync() {
    try {
        disconnect()
    } catch (e: IOException) {
        e.logFailure("ConnectionReuse", "Failure in disconnect")
    }
}
