package me.zhanghai.android.files.filelist

import android.app.ApplicationExitInfo
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.debuglog.RotatingLogFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenTabsDebugLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    // The real source reads the setting, whose class cannot be initialized in a test that runs
    // after one that used it without the application.
    private val originalEnabledSource = DebugLog.enabledSource

    private fun setApplication() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
    }

    @Test
    fun theFileLineHasATimestampAndTheTagButNoPath() {
        val line = OpenTabsLog.fileLine("save tabs=3 selected=1 result=written", 0)
        assertEquals(true, line.endsWith(" OpenTabs save tabs=3 selected=1 result=written"))
        assertEquals(true, Regex("""^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}(Z|[+-]\d\d:\d\d) OpenTabs """).containsMatchIn(line))
    }

    private fun logText(log: RotatingLogFile): String {
        DebugLog.flush()
        return log.files().joinToString("") { it.readText() }
    }

    private fun prepareLog(debugLogOn: Boolean): RotatingLogFile {
        setApplication()
        DebugLog.enabledSource = { debugLogOn }
        OpenTabsLog.sink = OpenTabsLog.debugLogSink
        return DebugLog.logFile().also { it.clear() }
    }

    @After
    fun resetState() {
        OpenTabsLog.sink = OpenTabsLog.debugLogSink
        DebugLog.enabledSource = originalEnabledSource
    }

    @Test
    fun openTabsLinesAreNotInTheDebugLogFileWhileTheSettingIsOff() {
        val log = prepareLog(debugLogOn = false)
        OpenTabsLog.log("save tabs=2 selected=0 result=written")
        OpenTabsLog.log("restore source=prefs tabs=3 selected=1 explicitPath=false")
        assertEquals("", logText(log))
    }

    @Test
    fun openTabsLinesAreInTheDebugLogFileWhileTheSettingIsOn() {
        val log = prepareLog(debugLogOn = true)
        OpenTabsLog.log("save tabs=2 selected=0 result=written")
        assertTrue(logText(log).contains(" OpenTabs save tabs=2 selected=0 result=written"))
    }

    @Test
    fun theExitReasonIsNeitherAskedNorLoggedWhileTheSettingIsOff() {
        val lines = mutableListOf<String>()
        OpenTabsLog.sink = { lines += it }
        PreviousProcessExit.logAtStartup(enabled = false)
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun theExitReasonIsLoggedWhileTheSettingIsOn() {
        setApplication()
        val lines = mutableListOf<String>()
        OpenTabsLog.sink = { lines += it }
        PreviousProcessExit.logAtStartup(enabled = true)
        assertEquals(1, lines.size)
        assertTrue(lines.single().startsWith("previous exit"))
    }

    @Test
    fun theExitReasonFollowsTheDebugLogSetting() {
        setApplication()
        val lines = mutableListOf<String>()
        OpenTabsLog.sink = { lines += it }
        DebugLog.enabledSource = { false }
        PreviousProcessExit.logAtStartup()
        assertEquals(emptyList<String>(), lines)
        DebugLog.enabledSource = { true }
        PreviousProcessExit.logAtStartup()
        assertEquals(1, lines.size)
    }

    @Test
    fun exitReasonsAreNamedWithoutTheSystemDescription() {
        assertEquals("low_memory", PreviousProcessExit.reasonName(ApplicationExitInfo.REASON_LOW_MEMORY))
        assertEquals("crash", PreviousProcessExit.reasonName(ApplicationExitInfo.REASON_CRASH))
        assertEquals("signaled", PreviousProcessExit.reasonName(ApplicationExitInfo.REASON_SIGNALED))
        assertEquals("user_requested", PreviousProcessExit.reasonName(ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals("unknown", PreviousProcessExit.reasonName(-5))
    }
}
