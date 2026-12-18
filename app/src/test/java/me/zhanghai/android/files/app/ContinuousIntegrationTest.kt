/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Architecture review T-2: CI only ran lintVitalRelease, not the full Android Lint. */
class ContinuousIntegrationTest {
    private val workflow = File("../.github/workflows/android.yml").readText()

    @Test
    fun ciRunsTheFullAndroidLint() {
        assertTrue(
            "android.yml does not run lintDebug",
            Regex("""run: \./gradlew [^\n]*\blintDebug\b""").containsMatchIn(workflow)
        )
    }

    @Test
    fun theJdkStepNameMatchesTheInstalledVersion() {
        val step = Regex("""- name: Set up JDK (\d+)\n\s+uses: actions/setup-java[^\n]*\n\s+with:\n\s+distribution: '[^']+'\n\s+java-version: '(\d+)'""")
            .find(workflow)
        assertTrue("JDK step not found in android.yml", step != null)
        assertEquals(step!!.groupValues[2], step.groupValues[1])
    }
}
