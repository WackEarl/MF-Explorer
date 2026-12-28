/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

object FtpServerStartCheck {
    /**
     * Apache FtpServer accepts a login with an empty password; without a password the server may
     * therefore only run anonymously.
     */
    fun isAllowed(anonymousLogin: Boolean, password: String): Boolean =
        anonymousLogin || password.isNotEmpty()
}
