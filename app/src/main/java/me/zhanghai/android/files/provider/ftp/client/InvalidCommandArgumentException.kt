/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java.io.IOException

/** An argument contains a character that an FTP command cannot carry. */
class InvalidCommandArgumentException :
    IOException("Unsupported character in an FTP command argument")
