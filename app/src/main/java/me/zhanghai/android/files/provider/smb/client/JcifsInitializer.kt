/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import jcifs.context.SingletonContext
import java.util.Properties

/**
 * Initializes jCIFS-NG once, on first use. It used to be initialized at every app start, although
 * it is only needed to resolve SMB host names and to scan the local network for SMB servers.
 * Call [ensureInitialized] before using [SingletonContext.getInstance].
 */
internal object JcifsInitializer {

    private val initialized = lazy {
        initializeSingletonContext()
    }

    val isInitialized: Boolean
        get() = initialized.isInitialized()

    fun ensureInitialized() {
        initialized.value
    }

    private fun initializeSingletonContext() {
        // SingletonContext.init() calls NameServiceClientImpl.initCache() which connects to network.
        SingletonContext.init(
            Properties().apply {
                setProperty("jcifs.netbios.cachePolicy", "0")
                setProperty("jcifs.smb.client.maxVersion", "SMB1")
            }
        )
    }
}
