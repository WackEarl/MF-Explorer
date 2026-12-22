/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import me.zhanghai.android.files.app.installProviderHooks
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.archive.archiver.ArchiveReader
import me.zhanghai.android.files.provider.root.RootStrategy
import me.zhanghai.android.files.provider.root.RootablePath
import me.zhanghai.android.files.provider.root.callRootable
import me.zhanghai.android.files.settings.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.nio.charset.Charset

/**
 * Review #217, A-3: what the providers read from the settings must keep following the settings.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProviderHooksTest {
    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        installProviderHooks()
    }

    @After
    fun tearDown() {
        ProviderHooks.rootStrategy = { RootStrategy.AUTOMATIC }
        ProviderHooks.archiveFileNameEncoding = { "UTF-8" }
        ProviderHooks.storageVolumes = { emptyList() }
    }

    /** A path that is a [RootablePath] and nothing else; only `isRootRequired` is ever called. */
    private fun rootablePath(isRootRequired: Boolean): Path =
        Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(Path::class.java, RootablePath::class.java)
        ) { _, method, _ ->
            check(method.name == "isRootRequired") { "Unexpected call of ${method.name}" }
            isRootRequired
        } as Path

    private fun callRootable(path: Path): String =
        callRootable(path, false, "local", "root") { this }

    @Test
    fun anArchiveNameUsesTheConfiguredEncoding() {
        assertEquals(Charset.forName("UTF-8"), ArchiveReader.archiveFileNameCharset)

        Settings.ARCHIVE_FILE_NAME_ENCODING.putValue("ISO-8859-1")

        val charset = ArchiveReader.archiveFileNameCharset
        assertEquals(Charset.forName("ISO-8859-1"), charset)
        // A name with an umlaut, as written by a ZIP tool that used ISO-8859-1.
        val name = String(byteArrayOf(0x4D, 0xFC.toByte(), 0x6C, 0x6C, 0x65, 0x72), charset)
        assertEquals("M\u00FCller", name)
    }

    @Test
    fun rootStrategyFollowsTheSetting() {
        val rootRequired = rootablePath(true)
        val rootNotRequired = rootablePath(false)

        Settings.ROOT_STRATEGY.putValue(RootStrategy.NEVER)
        assertEquals("local", callRootable(rootRequired))
        assertEquals("local", callRootable(rootNotRequired))

        Settings.ROOT_STRATEGY.putValue(RootStrategy.ALWAYS)
        assertEquals("root", callRootable(rootRequired))
        assertEquals("root", callRootable(rootNotRequired))

        Settings.ROOT_STRATEGY.putValue(RootStrategy.AUTOMATIC)
        assertEquals("root", callRootable(rootRequired))
        assertEquals("local", callRootable(rootNotRequired))
    }
}
