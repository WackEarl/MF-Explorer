/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import androidx.lifecycle.LiveData
import me.zhanghai.android.files.app.appInitializers
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.WebDavServerAuthenticator
import me.zhanghai.android.files.util.valueCompat
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.lang.reflect.Field
import java.util.concurrent.TimeUnit

/**
 * Architecture review B-4 regression test.
 *
 * Uses only APIs present before the fix so this test compiles unchanged against the old code,
 * fails there because cached remote clients survive network loss and storage edits, and passes
 * with the fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NetworkInvalidationRegressionTest {
    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, app)
        WebDavClient.authenticator = WebDavServerAuthenticator
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (!FileSystemProviders.isInstalled) {
            appInitializers.firstOrNull { it.toString().contains("initializeFileSystemProviders") }
                ?.invoke()
                ?: error("initializeFileSystemProviders not found in appInitializers")
            registeredNetworkCallbacks = shadowOf(cm).networkCallbacks.toList()
        } else if (registeredNetworkCallbacks.isEmpty()) {
            // Another test in the same JVM already installed FileSystemProviders without running
            // initializeFileSystemProviders(); register the invalidator if present on this branch.
            runCatching {
                val clazz = Class.forName(
                    "me.zhanghai.android.files.provider.common.RemoteConnectionInvalidator"
                )
                val instance = clazz.getField("INSTANCE").get(null)
                clazz.getMethod("register", Context::class.java, LiveData::class.java)
                    .invoke(instance, app, Settings.STORAGES)
            }
            registeredNetworkCallbacks = shadowOf(cm).networkCallbacks.toList()
        }
    }

    private fun webDavClientsMap(): MutableMap<*, *> {
        val field: Field = WebDavClient::class.java.getDeclaredField("clients")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return field.get(WebDavClient) as MutableMap<*, *>
    }

    private fun seedCachedWebDavClient(host: String) {
        val authority = WebDavAuthority(WebDavProtocol.DAV, host, 80, "")
        val getClient = WebDavClient::class.java.getDeclaredMethod(
            "getClient", WebDavAuthority::class.java
        )
        getClient.isAccessible = true
        getClient.invoke(WebDavClient, authority)
        assertTrue(
            "expected WebDavClient cache to hold the client before invalidation",
            webDavClientsMap().isNotEmpty()
        )
    }

    private fun awaitCondition(timeoutMs: Long = 3_000L, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) {
                return true
            }
            Thread.sleep(20)
        }
        return condition()
    }

    @Test
    fun networkLossDropsCachedWebDavClients() {
        seedCachedWebDavClient("127.0.0.1")

        val network = ShadowNetwork.newInstance(42)
        for (callback in registeredNetworkCallbacks) {
            callback.onAvailable(network)
            callback.onLost(network)
        }

        assertTrue(
            "cached WebDAV clients were not dropped after default network loss",
            awaitCondition { webDavClientsMap().isEmpty() }
        )
    }

    @Test
    fun storageChangeDropsCachedWebDavClients() {
        val previousStorages = Settings.STORAGES.valueCompat
        try {
            Settings.STORAGES.putValue(listOf(FileSystemRoot("First", true)))
            shadowOf(Looper.getMainLooper()).idle()
            // Let any async invalidation triggered by the baseline storage write finish before seeding.
            Thread.sleep(200)

            seedCachedWebDavClient("127.0.0.2")

            Settings.STORAGES.putValue(listOf(FileSystemRoot("Edited", true)))
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(
                "cached WebDAV clients were not dropped after editing a storage",
                awaitCondition { webDavClientsMap().isEmpty() }
            )
        } finally {
            Settings.STORAGES.putValue(previousStorages)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    companion object {
        private var registeredNetworkCallbacks: List<ConnectivityManager.NetworkCallback> =
            emptyList()
    }
}
