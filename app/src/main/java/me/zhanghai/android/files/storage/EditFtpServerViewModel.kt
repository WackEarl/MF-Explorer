/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import java.nio.charset.Charset

class EditFtpServerViewModel : BaseEditServerViewModel<FtpServer>() {
    val charsets = Charset.availableCharsets().values.toList()

    override fun addTransientServer(server: FtpServer) {
        FtpServerAuthenticator.addTransientServer(server)
    }

    override fun removeTransientServer(server: FtpServer) {
        FtpServerAuthenticator.removeTransientServer(server)
    }
}
