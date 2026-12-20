/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.content.ComponentName
import android.content.pm.PackageManager
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.filejob.FileJobReceiver
import me.zhanghai.android.files.ftpserver.FtpServerReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Architecture review S-3 and the file name part of S-2. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManifestHardeningTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun manifestText(): String =
        java.io.File("src/main/AndroidManifest.xml").readText()

    @Test
    fun receiversSayExplicitlyThatTheyAreNotExported() {
        for (receiver in listOf(FileJobReceiver::class.java, FtpServerReceiver::class.java)) {
            val name = receiver.name.substringAfterLast('.')
            val declaration = Regex("""<receiver\s+android:name="${Regex.escape(receiver.name)}"[^>]*>""")
                .find(manifestText())?.value
            assertTrue("$name is not declared in the manifest", declaration != null)
            assertEquals(
                "$name does not declare android:exported=\"false\": $declaration",
                true, declaration!!.contains("""android:exported="false"""")
            )
            val info = context.packageManager.getReceiverInfo(
                ComponentName(context, receiver), PackageManager.GET_RECEIVERS
            )
            assertFalse("$name is exported", info.exported)
        }
    }

    @Test
    fun networkSecurityConfigHasACorrectlySpelledName() {
        assertEquals(
            true,
            manifestText().contains("""android:networkSecurityConfig="@xml/network_security_config"""")
        )
        assertEquals(false, manifestText().contains("netework"))
        assertNotEquals(0, context.resources.getIdentifier(
            "network_security_config", "xml", context.packageName
        ))
    }

    @Test
    fun fileProviderAuthorityFieldIsSpelledCorrectly() {
        val field = BuildConfig::class.java.fields.map { it.name }
        assertEquals(true, "FILE_PROVIDER_AUTHORITY" in field)
        assertEquals(false, "FILE_PROVIDIER_AUTHORITY" in field)
    }
}
