/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/**
 * The launcher shortcuts "Downloads" and "FTP server" used an intent with only
 * `android:targetPackage`. `Intent.parseIntent()` sets the component only when both
 * `android:targetPackage` and `android:targetClass` are present, so the shortcut intent was
 * implicit. Its custom action is also declared by upstream Material Files, so with both apps
 * installed the launcher showed a chooser "MF Explorer / MF Explorer".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutTargetTest {
    private val context = RuntimeEnvironment.getApplication()
    private val packageManager: PackageManager = context.packageManager

    private data class ShortcutIntent(
        val action: String?,
        val targetPackage: String?,
        val targetClass: String?
    ) {
        /** Mirrors `Intent.parseIntent()`: the component is set only if both are present. */
        val parsedComponent: ComponentName?
            get() = if (targetPackage != null && targetClass != null) {
                ComponentName(targetPackage, targetClass)
            } else {
                null
            }
    }

    private fun readShortcutIntents(): List<ShortcutIntent> {
        val intents = mutableListOf<ShortcutIntent>()
        context.resources.getXml(R.xml.shortcuts).use { parser ->
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "intent") {
                    intents += ShortcutIntent(
                        action = parser.getAttributeValue(ANDROID_NS, "action"),
                        targetPackage = parser.getAttributeValue(ANDROID_NS, "targetPackage"),
                        targetClass = parser.getAttributeValue(ANDROID_NS, "targetClass")
                    )
                }
                event = parser.next()
            }
        }
        return intents
    }

    @Test
    fun everyStaticShortcutIntentHasAnExplicitComponent() {
        val intents = readShortcutIntents()
        assertEquals(2, intents.size)
        for (shortcutIntent in intents) {
            val component = shortcutIntent.parsedComponent
            assertNotNull(
                "Shortcut intent ${shortcutIntent.action} is implicit: targetPackage=" +
                    "${shortcutIntent.targetPackage}, targetClass=${shortcutIntent.targetClass}",
                component
            )
            assertEquals(context.packageName, component?.packageName)
        }
    }

    @Test
    fun everyStaticShortcutIntentTargetsTheActivityForItsAction() {
        for (shortcutIntent in readShortcutIntents()) {
            val component = requireNotNull(shortcutIntent.parsedComponent) {
                "Shortcut intent ${shortcutIntent.action} is implicit"
            }
            val activityInfo: ActivityInfo = packageManager.getActivityInfo(component, 0)
            assertTrue("${component.className} is not exported", activityInfo.exported)
            val actionIntent = Intent(shortcutIntent.action).setPackage(context.packageName)
            val handlers = packageManager.queryIntentActivities(actionIntent, 0)
                .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            assertTrue(
                "${component.className} does not handle ${shortcutIntent.action}: $handlers",
                component in handlers
            )
        }
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
