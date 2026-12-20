/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.isPdf
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.EXTERNAL_PDF_VIEWER_CLASS_NAME
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.INTERNAL_PDF_VIEWER_CLASS_NAME
import me.zhanghai.android.files.util.INTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.chooserWithOwnPdfViewer
import me.zhanghai.android.files.util.INTERNAL_AUDIO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.chooserWithOwnAudioPlayer
import me.zhanghai.android.files.util.chooserWithOwnVideoPlayer
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser

class OpenFileAsDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(getString(R.string.file_open_as_title_format, args.path.name))
            .apply {
                val items = FILE_TYPES.map { getString(it.first) }.toTypedArray<CharSequence>()
                setItems(items) { _, which -> openAs(FILE_TYPES[which].second) }
            }
            .create()

    private fun openAs(mimeType: MimeType) {
        val viewIntent = args.path.fileProviderUri.createViewIntent(mimeType)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .apply { extraPath = args.path }
        // "Video", "Any file" and a PDF type list the exported alias of the video player or of
        // the PDF viewer, and a start through an alias counts as a call from another app, which
        // may not play or show a URI of this app's file provider. Use the same chooser as "Open
        // with": the aliases are left out, and this app's entries are explicit intents to the
        // player or the viewer itself. "Any file" offers both.
        val intent = when {
            mimeType == MimeType.ANY ->
                viewIntent.withChooser(
                    Intent(viewIntent).setComponent(
                        ComponentName(BuildConfig.APPLICATION_ID, INTERNAL_VIDEO_PLAYER_CLASS_NAME)
                    ),
                    Intent(viewIntent).setComponent(
                        ComponentName(BuildConfig.APPLICATION_ID, INTERNAL_PDF_VIEWER_CLASS_NAME)
                    )
                ).putExtra(
                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                    arrayOf(
                        ComponentName(
                            BuildConfig.APPLICATION_ID, EXTERNAL_VIDEO_PLAYER_CLASS_NAME
                        ),
                        ComponentName(BuildConfig.APPLICATION_ID, EXTERNAL_PDF_VIEWER_CLASS_NAME)
                    )
                )
            mimeType.isAudio ->
                viewIntent.chooserWithOwnAudioPlayer(
                    Intent(viewIntent).setComponent(
                        ComponentName(BuildConfig.APPLICATION_ID, INTERNAL_AUDIO_PLAYER_CLASS_NAME)
                    )
                )
            mimeType.isVideo ->
                viewIntent.chooserWithOwnVideoPlayer(
                    Intent(viewIntent).setComponent(
                        ComponentName(BuildConfig.APPLICATION_ID, INTERNAL_VIDEO_PLAYER_CLASS_NAME)
                    )
                )
            mimeType.isPdf ->
                viewIntent.chooserWithOwnPdfViewer(
                    Intent(viewIntent).setComponent(
                        ComponentName(BuildConfig.APPLICATION_ID, INTERNAL_PDF_VIEWER_CLASS_NAME)
                    )
                )
            else -> viewIntent.withChooser()
        }
        startActivitySafe(intent)
        finish()
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)

        finish()
    }

    companion object {
        private val FILE_TYPES = listOf(
            R.string.file_open_as_type_text to "text/plain",
            R.string.file_open_as_type_image to "image/*",
            R.string.file_open_as_type_audio to "audio/*",
            R.string.file_open_as_type_video to "video/*",
            R.string.file_open_as_type_directory to MimeType.DIRECTORY.value,
            R.string.file_open_as_type_any to "*/*"
        ).map { it.first to it.second.asMimeType() }
    }

    @Parcelize
    class Args(val path: @WriteWith<ParcelableParceler> Path) : ParcelableArgs
}
