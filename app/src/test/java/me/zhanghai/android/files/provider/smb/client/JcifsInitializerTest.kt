/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Architecture review O-2: jCIFS-NG was initialized at every app start, although it is only used
 * to resolve SMB host names and to scan the local network for SMB servers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JcifsInitializerTest {
    @Test
    fun appStartDoesNotInitializeJcifs() {
        val initializers = File("src/main/java/me/zhanghai/android/files/app/AppInitializers.kt").readText()

        assertFalse(
            "AppInitializers.kt still initializes jCIFS-NG",
            "SingletonContext" in initializers
        )
    }

    @Test
    fun jcifsIsInitializedOnFirstUse() {
        JcifsInitializer.ensureInitialized()

        assertTrue(JcifsInitializer.isInitialized)
        // A second call does not initialize again.
        JcifsInitializer.ensureInitialized()
        assertTrue(JcifsInitializer.isInitialized)
    }

    @Test
    fun everyUseOfTheJcifsContextInitializesItFirst() {
        val root = File("src/main/java/me/zhanghai/android/files")
        val users = root.walkTopDown().filter { it.extension == "kt" }
            .filter { it.name != "JcifsInitializer.kt" }
            .flatMap { file -> file.readLines().mapIndexed { index, line -> Triple(file, index, line) } }
            .filter { (_, _, line) -> "SingletonContext.getInstance()" in line }
            .toList()
        assertTrue("no use of SingletonContext.getInstance() found", users.isNotEmpty())
        for ((file, index, _) in users) {
            val previous = file.readLines()[index - 1].trim()
            assertEquals(
                file.name + ":" + (index + 1) + " uses SingletonContext.getInstance() without initializing jCIFS-NG first",
                "JcifsInitializer.ensureInitialized()", previous
            )
        }
    }
}
