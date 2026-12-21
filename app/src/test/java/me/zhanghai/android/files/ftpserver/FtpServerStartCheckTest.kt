/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ftpserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FtpServerStartCheckTest {
    @Test
    fun emptyPasswordWithoutAnonymousLoginIsRefused() {
        assertFalse(FtpServerStartCheck.isAllowed(anonymousLogin = false, password = ""))
    }

    @Test
    fun nonEmptyPasswordIsAllowed() {
        assertTrue(FtpServerStartCheck.isAllowed(anonymousLogin = false, password = "x"))
    }

    @Test
    fun whitespacePasswordCountsAsAPassword() {
        assertTrue(FtpServerStartCheck.isAllowed(anonymousLogin = false, password = " "))
    }

    @Test
    fun anonymousLoginIsAllowedWithEmptyPassword() {
        assertTrue(FtpServerStartCheck.isAllowed(anonymousLogin = true, password = ""))
    }

    @Test
    fun anonymousLoginIsAllowedWithPassword() {
        assertTrue(FtpServerStartCheck.isAllowed(anonymousLogin = true, password = "x"))
    }
}
