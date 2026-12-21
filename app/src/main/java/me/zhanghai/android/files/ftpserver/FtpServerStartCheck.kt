/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

object FtpServerStartCheck {
    /**
     * Apache FtpServer lässt einen Login mit leerem Passwort zu; ohne Passwort darf der Server
     * deshalb nur anonym laufen.
     */
    fun isAllowed(anonymousLogin: Boolean, password: String): Boolean =
        anonymousLogin || password.isNotEmpty()
}
