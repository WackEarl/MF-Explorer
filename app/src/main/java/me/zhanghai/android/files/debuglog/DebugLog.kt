/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.debuglog

import android.util.Log
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.isApplicationInitialized
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.util.concurrent.Executors
import me.zhanghai.android.files.util.LogRedaction

/**
 * The optional debug log of the image viewer and the video player, for finding slow or hanging
 * image loads and playback problems (first frame, buffering, decoders, errors, seeks) on a
 * device without adb. Off unless the setting is on. Lines go to a rotating file in the app's
 * private storage and, with the same tag, to logcat.
 *
 * Lines never contain a path, host or share name, only a hash of the file name and the type of
 * the source. See [me.zhanghai.android.files.viewer.image.ViewerLoadTiming] and
 * [me.zhanghai.android.files.viewer.video.VideoPlayerDebugLog].
 */
internal object DebugLog {
    const val TAG = "MfxViewerTiming"

    private const val DIRECTORY = "logs"
    private const val FILE_NAME = "viewer-debug.log"

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DebugLog").apply { isDaemon = true }
    }

    @Volatile
    private var logFile: RotatingLogFile? = null

    /** Where [isEnabled] reads the setting from; replaced in tests. */
    @Volatile
    internal var enabledSource: () -> Boolean = enabled@{
        // Touching the settings without the application or the file system providers, which
        // their defaults need, would leave their class unusable for the rest of the process,
        // e.g. for later unit tests. The app sets up both before anything logs.
        if (!isApplicationInitialized || !FileSystemProviders.isInstalled) {
            return@enabled false
        }
        try {
            Settings.DEBUG_LOG.valueCompat
        } catch (t: Throwable) {
            // E.g. in unit tests without the application.
            false
        }
    }

    val isEnabled: Boolean
        get() = enabledSource()

    fun logFile(): RotatingLogFile = logFile ?: synchronized(this) {
        logFile ?: RotatingLogFile(File(File(application.filesDir, DIRECTORY), FILE_NAME))
            .also { logFile = it }
    }

    /** Writes [line] if the debug log is on. Returns at once; writing happens on its own thread. */
    fun write(line: String) = write(line, isEnabled, ::logFile)

    internal fun write(line: String, enabled: Boolean, logFile: () -> RotatingLogFile) {
        if (!enabled) {
            return
        }
        Log.i(TAG, line)
        writer.execute { writeNow(line, logFile) }
    }

    internal fun writeNow(line: String, logFile: () -> RotatingLogFile) {
        try {
            logFile().append(line)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot write the debug log", LogRedaction.copyForLog(e))
        }
    }

    /** Waits until the lines written so far are in the file, e.g. before sharing it. */
    fun flush() {
        writer.submit {}.get()
    }
}
