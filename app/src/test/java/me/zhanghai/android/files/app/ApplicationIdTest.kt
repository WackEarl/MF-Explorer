/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * MF Explorer used the upstream application id `me.zhanghai.android.files`. It now has its own
 * application id, so it installs next to upstream Material Files. The `namespace` and the code
 * packages stay `me.zhanghai.android.files`, so every provider authority, shortcut target and
 * component package has to follow the application id instead of the namespace.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ApplicationIdTest {
    private val context = RuntimeEnvironment.getApplication()
    private val packageManager: PackageManager = context.packageManager

    @Test
    fun applicationIdIsTheOwnId() {
        assertEquals(OWN_APPLICATION_ID, BuildConfig.APPLICATION_ID)
        assertEquals(OWN_APPLICATION_ID, context.packageName)
    }

    @Test
    fun namespaceStaysTheUpstreamCodePackage() {
        // Activities keep their upstream class names; only the application id changed.
        assertEquals(
            "$UPSTREAM_PACKAGE.filelist.FileListActivity",
            me.zhanghai.android.files.filelist.FileListActivity::class.java.name
        )
    }

    @Test
    fun providerAuthoritiesFollowTheApplicationId() {
        val packageInfo = packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_PROVIDERS
        )
        val authorities = packageInfo.providers.orEmpty()
            .flatMap { it.authority.orEmpty().split(';') }
            .toSet()

        assertTrue(
            "AppProvider authority missing in $authorities",
            "$OWN_APPLICATION_ID.app_provider" in authorities
        )
        assertTrue(
            "FileProvider authority missing in $authorities",
            "$OWN_APPLICATION_ID.file_provider" in authorities
        )
        assertTrue(
            "ShizukuProvider authority missing in $authorities",
            "$OWN_APPLICATION_ID.shizuku" in authorities
        )
        // androidx.startup ships its own InitializationProvider with ${applicationId}.
        assertTrue(
            "InitializationProvider authority missing in $authorities",
            "$OWN_APPLICATION_ID.androidx-startup" in authorities
        )
        val upstream = authorities.filter { it.startsWith(UPSTREAM_PACKAGE) }
        assertTrue("Authorities still use the upstream id: $upstream", upstream.isEmpty())
    }

    @Test
    fun fileProviderUrisUseTheApplicationId() {
        assertEquals("$OWN_APPLICATION_ID.file_provider", BuildConfig.FILE_PROVIDIER_AUTHORITY)
    }

    @Test
    fun launcherActivityComponentUsesTheApplicationId() {
        val launchIntent = packageManager.getLaunchIntentForPackage(OWN_APPLICATION_ID)
        assertEquals(
            ComponentName(OWN_APPLICATION_ID, "$UPSTREAM_PACKAGE.filelist.FileListActivity"),
            launchIntent?.component
        )
    }

    @Test
    fun staticShortcutsTargetTheApplicationId() {
        val targets = mutableListOf<Pair<String?, String?>>()
        context.resources.getXml(R.xml.shortcuts).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "intent") {
                    targets += parser.getAttributeValue(ANDROID_NS, "action") to
                        parser.getAttributeValue(ANDROID_NS, "targetPackage")
                }
                event = parser.next()
            }
        }
        assertEquals(2, targets.size)
        for ((action, targetPackage) in targets) {
            assertEquals("Shortcut $action targets the wrong package", OWN_APPLICATION_ID, targetPackage)
        }
    }

    @Test
    fun customIntentActionsResolveInsideTheApp() {
        // The custom actions keep their upstream names. They stay unambiguous next to upstream
        // because the shortcuts and the code address them with an explicit package.
        for (action in listOf(
            "me.zhanghai.android.files.intent.action.VIEW_DOWNLOADS",
            "me.zhanghai.android.files.intent.action.MANAGE_FTP_SERVER",
            "me.zhanghai.android.files.intent.action.OPEN_FILE"
        )) {
            val intent = Intent(action).setPackage(OWN_APPLICATION_ID)
            if (action.endsWith("OPEN_FILE")) {
                intent.type = "*/*"
            }
            val resolved = packageManager.queryIntentActivities(intent, 0)
                .map { it.activityInfo.packageName }
                .toSet()
            assertFalse("No activity for $action", resolved.isEmpty())
            assertEquals(setOf(OWN_APPLICATION_ID), resolved)
        }
    }

    companion object {
        private const val OWN_APPLICATION_ID = "com.wackearl.mfexplorer"
        private const val UPSTREAM_PACKAGE = "me.zhanghai.android.files"
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
