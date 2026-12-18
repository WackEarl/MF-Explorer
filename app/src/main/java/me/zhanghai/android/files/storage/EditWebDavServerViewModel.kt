/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

class EditWebDavServerViewModel : BaseEditServerViewModel<WebDavServer>() {
    override fun addTransientServer(server: WebDavServer) {
        WebDavServerAuthenticator.addTransientServer(server)
    }

    override fun removeTransientServer(server: WebDavServer) {
        WebDavServerAuthenticator.removeTransientServer(server)
    }
}
