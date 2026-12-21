/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private val releaseSmokeWorkflow by lazy {
        File("../.github/workflows/android-release-smoke.yml").readText()
    }

    /** Review #217 T-1: R8 only ran in the tag workflow, and the release APK was never started. */
    @Test
    fun releaseSmokeWorkflowBuildsTheMinifiedRelease() {
        assertTrue(
            "android-release-smoke.yml does not run assembleRelease",
            releaseSmokeWorkflow.contains("assembleRelease")
        )
        assertTrue(
            "android-release-smoke.yml does not run release-smoke.sh",
            releaseSmokeWorkflow.contains("release-smoke.sh")
        )
    }

    @Test
    fun releaseSmokeWorkflowUsesNoSecrets() {
        assertFalse(
            "android-release-smoke.yml uses secrets",
            releaseSmokeWorkflow.contains("secrets.")
        )
    }
}
