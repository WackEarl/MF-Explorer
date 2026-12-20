/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.app.ShareCompat
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.app.appClassLoader
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.packageManager
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.compat.removeFlagsCompat
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.intentType
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.viewer.image.ImageViewerActivity
import me.zhanghai.android.files.viewer.video.VideoPlayerActivity
import me.zhanghai.android.files.file.isPdf
import me.zhanghai.android.files.viewer.pdf.PdfViewerActivity
import kotlin.reflect.KClass

fun <T : Context> KClass<T>.createIntent(): Intent = Intent(application, java)

fun CharSequence.createSendTextIntent(htmlText: String? = null): Intent =
    // The context parameter here is only used for passing calling activity information and starting
    // chooser activity, neither of which we care about.
    ShareCompat.IntentBuilder(application)
        .setType(MimeType.TEXT_PLAIN.value)
        .setText(this)
        .apply { htmlText?.let { setHtmlText(it) } }
        .intent
        // FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET is unnecessarily added by ShareCompat.IntentBuilder.
        .apply {
            @Suppress("DEPRECATION")
            removeFlagsCompat(Intent.FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET)
        }

fun KClass<Intent>.createLaunchApp(packageName: String): Intent? =
    packageManager.getLaunchIntentForPackage(packageName)

fun KClass<Intent>.createPickImage(allowMultiple: Boolean = false): Intent =
    MimeType.IMAGE_ANY.createPickFileIntent(allowMultiple)

fun KClass<Intent>.createPickOrCaptureImageWithChooser(
    allowPickMultiple: Boolean = false,
    captureOutputUri: Uri
): Intent =
    createPickImage(allowPickMultiple)
        .withChooser(captureOutputUri.createCaptureImage())

fun KClass<Intent>.createSyncSettings(
    authorities: Array<out String>? = null,
    accountTypes: Array<out String>? = null
): Intent =
    Intent(Settings.ACTION_SYNC_SETTINGS).apply {
        if (!authorities.isNullOrEmpty()) {
            putExtra(Settings.EXTRA_AUTHORITIES, authorities)
        }
        if (!accountTypes.isNullOrEmpty()) {
            putExtra(Settings.EXTRA_ACCOUNT_TYPES, accountTypes)
        }
    }

fun KClass<Intent>.createSyncSettingsWithAuthorities(vararg authorities: String) =
    createSyncSettings(authorities = authorities)

fun KClass<Intent>.createSyncSettingsWithAccountType(vararg accountTypes: String) =
    createSyncSettings(accountTypes = accountTypes)

fun KClass<Intent>.createViewAppInMarket(packageName: String): Intent =
    Uri.parse("market://details?id=$packageName").createViewIntent()

// @see com.android.documentsui.inspector.InspectorController.createGeoIntent
// @see https://developer.android.com/guide/components/intents-common.html#Maps
fun KClass<Intent>.createViewLocation(latitude: Float, longitude: Float, label: String): Intent =
    Uri.parse("geo:0,0?q=$latitude,$longitude(${Uri.encode(label)})").createViewIntent()

fun <T : Parcelable> Intent.getParcelableExtraSafe(key: String?): T? {
    setExtrasClassLoader(appClassLoader)
    return getParcelableExtra(key)
}

fun Intent.getParcelableArrayExtraSafe(key: String?): Array<Parcelable>? {
    setExtrasClassLoader(appClassLoader)
    return getParcelableArrayExtra(key)
}

fun <T : Parcelable?> Intent.getParcelableArrayListExtraSafe(key: String?): ArrayList<T>? {
    setExtrasClassLoader(appClassLoader)
    return getParcelableArrayListExtra(key)
}

fun Intent.withChooser(title: CharSequence? = null, vararg initialIntents: Intent): Intent =
    Intent.createChooser(this, title).apply {
        putExtra(Intent.EXTRA_INITIAL_INTENTS, initialIntents)
    }

fun Intent.withChooser(vararg initialIntents: Intent) = withChooser(null, *initialIntents)

fun Uri.createEditIntent(mimeType: MimeType): Intent =
    Intent(Intent.ACTION_EDIT)
        // Calling setType() will clear data.
        .setDataAndType(this, mimeType.intentType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

fun MimeType.createPickFileIntent(allowMultiple: Boolean = false) =
    Intent(Intent.ACTION_OPEN_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
        .setType(value)
        .apply {
            if (allowMultiple) {
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
        }

fun Collection<MimeType>.createPickFileIntent(allowMultiple: Boolean = false): Intent =
    (singleOrNull() ?: MimeType.ANY).createPickFileIntent(allowMultiple)
        .apply {
            if (size > 1) {
                putExtra(Intent.EXTRA_MIME_TYPES, map { it.value }.toTypedArray())
            }
        }

fun Uri.createSendImageIntent(text: CharSequence? = null): Intent =
    createSendStreamIntent(MimeType.IMAGE_ANY).apply {
        text?.let {
            // For maximum compatibility.
            putExtra(Intent.EXTRA_TEXT, it)
            putExtra(Intent.EXTRA_TITLE, it)
            putExtra(Intent.EXTRA_SUBJECT, it)
            // HACK: WeChat moments respects this extra only.
            putExtra("Kdescription", it)
        }
    }

fun Uri.createSendStreamIntent(mimeType: MimeType): Intent =
    listOf(this).createSendStreamIntent(listOf(mimeType))

fun Collection<Uri>.createSendStreamIntent(mimeTypes: Collection<MimeType>): Intent =
    // Use ShareCompat.IntentBuilder for its migrateExtraStreamToClipData() because
    // Intent.migrateExtraStreamToClipData() won't promote child ClipData and flags to the chooser
    // intent, breaking third party share sheets.
    // The context parameter here is only used for passing calling activity information and starting
    // chooser activity, neither of which we care about.
    ShareCompat.IntentBuilder(application)
        .setType(mimeTypes.intentType)
        .apply { forEach { addStream(it) } }
        .intent
        // FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET is unnecessarily added by ShareCompat.IntentBuilder.
        .apply {
            @Suppress("DEPRECATION")
            removeFlagsCompat(Intent.FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET)
        }

fun Uri.createDocumentsUiViewDirectoryIntent(): Intent =
    createViewIntent(MimeType.DIRECTORY)
        .apply { DocumentsContractCompat.getDocumentsUiPackage()?.let { setPackage(it) } }

fun Uri.createViewIntent(): Intent = Intent(Intent.ACTION_VIEW, this)

fun Uri.createViewIntent(mimeType: MimeType): Intent =
    Intent(Intent.ACTION_VIEW)
        // Calling setType() will clear data.
        .setDataAndType(this, mimeType.intentType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

/**
 * Makes an implicit `ACTION_VIEW` intent target this app's own [ImageViewerActivity] when an image
 * is opened from inside the app without asking for a chooser.
 *
 * An implicit `ACTION_VIEW image` intent matches this app's image viewer and "Save as" activity,
 * and the same activities of upstream Material Files when both are installed. The system then
 * shows a chooser with several entries that are all labelled "MF Explorer". An explicit component
 * skips that chooser. "Open with" (`withChooser = true`) keeps the implicit intent so the user can
 * still pick another app.
 */
fun Intent.setOwnImageViewerComponent(mimeType: MimeType, withChooser: Boolean): Intent =
    apply {
        if (!withChooser && mimeType.isImage) {
            component = ComponentName(
                BuildConfig.APPLICATION_ID,
                ImageViewerActivity::class.java.name
            )
        }
    }

/**
 * Makes an implicit `ACTION_VIEW` intent target this app's own [VideoPlayerActivity] when a video
 * is opened from inside the app without asking for a chooser. "Open with" (`withChooser = true`)
 * keeps the implicit intent so the user can still pick another video app.
 */
fun Intent.setOwnVideoPlayerComponent(mimeType: MimeType, withChooser: Boolean): Intent =
    apply {
        if (!withChooser && mimeType.isVideo) {
            component = ComponentName(
                BuildConfig.APPLICATION_ID,
                INTERNAL_VIDEO_PLAYER_CLASS_NAME
            )
        }
    }

/**
 * Makes an implicit `ACTION_VIEW` intent target this app's own audio player when an audio file is
 * opened from inside the app without asking for a chooser. "Open with" (`withChooser = true`)
 * keeps the implicit intent so the user can still pick another audio app.
 */
fun Intent.setOwnAudioPlayerComponent(mimeType: MimeType, withChooser: Boolean): Intent =
    apply {
        if (!withChooser && mimeType.isAudio) {
            component = ComponentName(
                BuildConfig.APPLICATION_ID,
                INTERNAL_AUDIO_PLAYER_CLASS_NAME
            )
        }
    }

/**
 * Makes an implicit `ACTION_VIEW` intent target this app's own [PdfViewerActivity] when a PDF
 * document is opened from inside the app without asking for a chooser. "Open with"
 * (`withChooser = true`) keeps the implicit intent so the user can still pick another PDF app.
 */
fun Intent.setOwnPdfViewerComponent(mimeType: MimeType, withChooser: Boolean): Intent =
    apply {
        if (!withChooser && mimeType.isPdf) {
            component = ComponentName(
                BuildConfig.APPLICATION_ID,
                INTERNAL_PDF_VIEWER_CLASS_NAME
            )
        }
    }

@Suppress("DEPRECATION")
fun Uri.createInstallPackageIntent(): Intent =
    Intent(Intent.ACTION_INSTALL_PACKAGE)
        .setDataAndType(this, MimeType.APK.value)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

fun Uri.createCaptureImage(): Intent =
    Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        .putExtra(MediaStore.EXTRA_OUTPUT, this)

/** The video player itself, which only this app can start. */
const val INTERNAL_VIDEO_PLAYER_CLASS_NAME =
    "me.zhanghai.android.files.viewer.video.VideoPlayerActivity"

/** The exported alias of the video player, which other apps start. */
const val EXTERNAL_VIDEO_PLAYER_CLASS_NAME =
    "me.zhanghai.android.files.viewer.video.VideoPlayerActivityExternal"

/**
 * The chooser of "Open with" for a video. The chooser lists the exported alias of the video
 * player, but a start through the alias counts as a call from another app, which may not play a
 * URI of this app's file provider. So the alias is left out, and this app's entry in the chooser
 * is an explicit intent to the player itself ([ownPlayer]), which only this app can start. The
 * other [initialIntents] follow it.
 */
fun Intent.chooserWithOwnVideoPlayer(ownPlayer: Intent, vararg initialIntents: Intent): Intent =
    withChooser(ownPlayer, *initialIntents).putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS,
        arrayOf(ComponentName(BuildConfig.APPLICATION_ID, EXTERNAL_VIDEO_PLAYER_CLASS_NAME))
    )

/** The audio player itself, which only this app can start. */
const val INTERNAL_AUDIO_PLAYER_CLASS_NAME =
    "me.zhanghai.android.files.viewer.audio.AudioPlayerActivity"

/** The exported alias of the audio player, which other apps start. */
const val EXTERNAL_AUDIO_PLAYER_CLASS_NAME =
    "me.zhanghai.android.files.viewer.audio.AudioPlayerActivityExternal"

/**
 * The chooser of "Open with" for an audio file, built like [chooserWithOwnVideoPlayer]: the
 * exported alias is left out and this app's entry is an explicit intent to the player itself.
 */
fun Intent.chooserWithOwnAudioPlayer(ownPlayer: Intent, vararg initialIntents: Intent): Intent =
    withChooser(ownPlayer, *initialIntents).putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS,
        arrayOf(ComponentName(BuildConfig.APPLICATION_ID, EXTERNAL_AUDIO_PLAYER_CLASS_NAME))
    )

/** The PDF viewer itself, which only this app can start. */
const val INTERNAL_PDF_VIEWER_CLASS_NAME =
    "me.zhanghai.android.files.viewer.pdf.PdfViewerActivity"

/** The exported alias of the PDF viewer, which other apps start. */
const val EXTERNAL_PDF_VIEWER_CLASS_NAME =
    "me.zhanghai.android.files.viewer.pdf.PdfViewerActivityExternal"

/**
 * The chooser of "Open with" for a PDF. The chooser lists the exported alias of the PDF viewer,
 * but a start through the alias counts as a call from another app, which may not show a URI of
 * this app's file provider. So the alias is left out, and this app's entry in the chooser is an
 * explicit intent to the viewer itself ([ownViewer]), which only this app can start. The other
 * [initialIntents] follow it.
 */
fun Intent.chooserWithOwnPdfViewer(ownViewer: Intent, vararg initialIntents: Intent): Intent =
    withChooser(ownViewer, *initialIntents).putExtra(
        Intent.EXTRA_EXCLUDE_COMPONENTS,
        arrayOf(ComponentName(BuildConfig.APPLICATION_ID, EXTERNAL_PDF_VIEWER_CLASS_NAME))
    )
