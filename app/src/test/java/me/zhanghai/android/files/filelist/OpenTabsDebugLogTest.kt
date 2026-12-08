package me.zhanghai.android.files.filelist

import android.app.ApplicationExitInfo
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.debuglog.RotatingLogFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun writeAlwaysWritesToTheLogFileEvenIfTheDebugLogSettingIsOff() {
        setApplication()
        val log = DebugLog.logFile()
        log.clear()
        DebugLog.write("viewer line", enabled = false) { log }
        DebugLog.flush()
        assertEquals("", log.files().joinToString("") { it.readText() })

        DebugLog.writeAlways(
            OpenTabsLog.fileLine("restore source=prefs tabs=3 selected=1 explicitPath=false")
        )
        DebugLog.flush()
        val text = log.files().joinToString("") { it.readText() }
        assertEquals(true, text.contains(" OpenTabs restore source=prefs tabs=3 selected=1 explicitPath=false"))
        assertFalse(text.contains("viewer line"))
    }

    @Test
    fun openTabsLogWritesTheLineToTheDebugLogFile() {
        setApplication()
        val log = DebugLog.logFile()
        log.clear()
        OpenTabsLog.log("save tabs=2 selected=0 result=written")
        DebugLog.flush()
        val text = log.files().joinToString("") { it.readText() }
        assertEquals(true, text.contains(" OpenTabs save tabs=2 selected=0 result=written"))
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
