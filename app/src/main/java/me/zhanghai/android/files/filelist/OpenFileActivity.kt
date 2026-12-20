/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import android.os.Bundle
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.setOwnImageViewerComponent
import me.zhanghai.android.files.util.setOwnVideoPlayerComponent
import me.zhanghai.android.files.util.setOwnAudioPlayerComponent
import me.zhanghai.android.files.util.setOwnPdfViewerComponent
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.showToast

class OpenFileActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intent = intent
        // Another app can send the path extra with a wrong type, which must not crash this
        // exported activity.
        val path = try {
            intent.extraPath
        } catch (e: RuntimeException) {
            null
        }
        val mimeType = intent.type?.asMimeTypeOrNull()
        // A pinned shortcut is started by the launcher, another app. It is accepted only with the
        // token that this app put into the shortcut, so another app cannot have an arbitrary path
        // opened. See ShortcutToken.
        if (path != null && mimeType != null) {
            if (ShortcutToken.verify(intent, path)) {
                openFile(path, mimeType)
            } else {
                showToast(
                    if (ShortcutToken.hasToken(intent)) {
                        R.string.shortcut_invalid
                    } else {
                        R.string.shortcut_outdated
                    }
                )
            }
        }
        finish()
    }

    private fun openFile(path: Path, mimeType: MimeType) {
        if (path.isArchivePath) {
            FileJobService.open(path, mimeType, false, this)
        } else {
            val intent = path.fileProviderUri.createViewIntent(mimeType)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .apply { extraPath = path }
                .setOwnImageViewerComponent(mimeType, withChooser = false)
                .setOwnVideoPlayerComponent(mimeType, withChooser = false)
                .setOwnAudioPlayerComponent(mimeType, withChooser = false)
                .setOwnPdfViewerComponent(mimeType, withChooser = false)
            startActivitySafe(intent)
        }
    }

    companion object {
        const val ACTION_OPEN_FILE = "me.zhanghai.android.files.intent.action.OPEN_FILE"

        fun createIntent(path: Path, mimeType: MimeType): Intent =
            Intent(ACTION_OPEN_FILE)
                .setPackage(application.packageName)
                .setType(mimeType.value)
                .apply { extraPath = path }
    }
}
