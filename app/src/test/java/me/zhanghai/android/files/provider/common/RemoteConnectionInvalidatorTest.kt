/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.content.Context
import android.net.ConnectivityManager
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.ftp.client.ClientPool
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.Storage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork

/**
 * Architecture review B-4: SMB, SFTP, FTP and WebDAV kept their cached connections when the
 * network changed or a storage was edited or removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RemoteConnectionInvalidatorTest {
    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private fun storage(name: String?): Storage = FileSystemRoot(name, true)

    private fun awaitInvalidations(count: Int) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (RemoteConnectionInvalidator.invalidationCount < count &&
            System.nanoTime() < deadline
        ) {
            Thread.sleep(10)
        }
    }

    /** Waits until no invalidation ran for a while, and returns the count then. */
    private fun settledCount(): Int {
        var last = RemoteConnectionInvalidator.invalidationCount
        var stableSince = System.nanoTime()
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            Thread.sleep(50)
            val now = RemoteConnectionInvalidator.invalidationCount
            if (now != last) {
                last = now
                stableSince = System.nanoTime()
            } else if (System.nanoTime() - stableSince > 700_000_000L) {
                return now
            }
        }
        return last
    }

    @Test
    fun clearingTheFtpPoolClosesTheIdleClients() {
        val closed = mutableListOf<String>()
        val pool = ClientPool<String, String>(
            isConnected = { true },
            disconnect = {},
            isAlive = { true },
            close = { closed += it }
        )
        pool.release("a", "a1")
        pool.release("b", "b1")

        pool.clear()

        assertEquals(listOf("a1", "b1"), closed.sorted())
        assertEquals(0, pool.pooledCount("a"))
        assertEquals(0, pool.pooledCount("b"))
        // A client released later is pooled again.
        pool.release("a", "a2")
        assertEquals(1, pool.pooledCount("a"))
    }

    @Test
    fun aLostOrReplacedDefaultNetworkDropsTheCachedConnections() {
        val context: Context = RuntimeEnvironment.getApplication()
        val shadow = shadowOf(
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        )
        val before = shadow.networkCallbacks.size
        RemoteConnectionInvalidator.register(context, Settings.STORAGES)
        assertEquals(before + 1, shadow.networkCallbacks.size)
        val callback = shadow.networkCallbacks.last()

        val start = settledCount()
        callback.onAvailable(ShadowNetwork.newInstance(1))
        settledCount()
        // The first network is the one the app already runs on.
        assertEquals(start, RemoteConnectionInvalidator.invalidationCount)

        callback.onLost(ShadowNetwork.newInstance(1))
        awaitInvalidations(start + 1)
        assertEquals(start + 1, RemoteConnectionInvalidator.invalidationCount)

        callback.onAvailable(ShadowNetwork.newInstance(2))
        settledCount()
        assertEquals(start + 1, RemoteConnectionInvalidator.invalidationCount)

        callback.onAvailable(ShadowNetwork.newInstance(3))
        awaitInvalidations(start + 2)
        assertEquals(start + 2, RemoteConnectionInvalidator.invalidationCount)
    }

    @Test
    fun editingOrRemovingAStorageDropsTheCachedConnections() {
        val first = storage("first")
        val second = storage("second")
        RemoteConnectionInvalidator.onStoragesChanged(listOf(first, second))
        val start = settledCount()

        // The same instances again, e.g. delivered again: no change.
        RemoteConnectionInvalidator.onStoragesChanged(listOf(first, second))
        settledCount()
        assertEquals(start, RemoteConnectionInvalidator.invalidationCount)

        // Edited: a new instance.
        RemoteConnectionInvalidator.onStoragesChanged(listOf(first, storage("edited")))
        awaitInvalidations(start + 1)
        assertEquals(start + 1, RemoteConnectionInvalidator.invalidationCount)

        // Removed.
        RemoteConnectionInvalidator.onStoragesChanged(listOf(first))
        awaitInvalidations(start + 2)
        assertEquals(start + 2, RemoteConnectionInvalidator.invalidationCount)
    }

    @Test
    fun theStoragesSettingIsObserved() {
        RemoteConnectionInvalidator.register(
            RuntimeEnvironment.getApplication(), Settings.STORAGES
        )
        val start = settledCount()
        Settings.STORAGES.putValue(listOf(storage("a")))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        Settings.STORAGES.putValue(listOf(storage("b")))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        awaitInvalidations(start + 1)
        assertTrue(
            "changing the storages did not drop the cached connections",
            RemoteConnectionInvalidator.invalidationCount > start
        )
    }
}
