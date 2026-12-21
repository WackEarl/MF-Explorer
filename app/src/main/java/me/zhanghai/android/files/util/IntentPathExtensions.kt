/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.compat.DocumentsContractCompat
import me.zhanghai.android.files.storage.createOrLog
import me.zhanghai.android.files.viewer.media.isMediaUriAllowedFromOtherApp
import java.net.URI

private const val EXTRA_PATH_URI = "${BuildConfig.APPLICATION_ID}.extra.PATH_URI"

var Intent.extraPath: Path?
    get() {
        val extraPathUri = getStringExtra(EXTRA_PATH_URI)
        extraPathUri?.let { URI::class.createOrLog(it) }?.let { return Paths.get(it) }
        data?.toPathOrNull()?.let { return it }
        val extraInitialUri = getParcelableExtraSafe<Uri>(DocumentsContractCompat.EXTRA_INITIAL_URI)
        extraInitialUri?.toPathOrNull()?.let { return it }
        val extraAbsolutePath = getStringExtra("org.openintents.extra.ABSOLUTE_PATH")
            ?.takeIfNotEmpty()
        extraAbsolutePath?.let { return Paths.get(it) }
        return null
    }
    set(value) {
        // We cannot put Path into intent here, otherwise we will crash other apps unmarshalling it.
        // We cannot put URI into intent here either, because ShortcutInfo uses PersistableBundle
        // which doesn't support Serializable.
        putExtra(EXTRA_PATH_URI, value?.toUri()?.toString())
    }

/**
 * The file that another app asks to save, if it may. The source comes from another app, so it is
 * never a `file:` URI, which has no access check at all, and never a URI of this app's own file
 * provider: either would let another app get this app to copy a private file of its own, or any
 * file that it can read, to a place the user picks. A URI of another app's provider is opened
 * through that provider, which checks the grant.
 */
val Intent.saveAsPath: Path?
    get() {
        val uri =
            when (action) {
                Intent.ACTION_VIEW -> data
                Intent.ACTION_SEND -> getParcelableExtraSafe(Intent.EXTRA_STREAM) as? Uri
                else -> null
            }
        return uri?.takeIf { isMediaUriAllowedFromOtherApp(it) }?.toPathOrNull()
    }

private fun Uri.toPathOrNull(): Path? =
    when (scheme) {
        ContentResolver.SCHEME_FILE, null -> path?.takeIfNotEmpty()?.let { Paths.get(it) }
        ContentResolver.SCHEME_CONTENT -> {
            val uri = URI::class.createOrLog(toString())
                // Some people use Uri.parse() without encoding their path. Let's try saving
                // them by calling the other URI constructor that encodes everything.
                ?: URI::class.createOrLog(scheme, userInfo, host, port, path, query, fragment)
            uri?.let { Paths.get(it) }
        }
        else -> null
    }

private const val EXTRA_PATH_URIS = "${BuildConfig.APPLICATION_ID}.extra.PATH_URIS"

/**
 * The files of a list, for example the images that the viewer can swipe through. Only framework
 * classes may be put in the intent, because the chooser and other apps unmarshal it: the list is
 * an array of strings, never a [java.io.Serializable]. An intent that comes from another app can
 * hold anything under this key, which then reads as no list: this never deserializes an object of
 * another app, and never casts to a type that it does not have.
 */
var Intent.extraPathList: List<Path>
    get() {
        val paths = try {
            getStringArrayExtra(EXTRA_PATH_URIS)?.mapNotNull { uriString ->
                URI::class.createOrLog(uriString)?.let { Paths.get(it) }
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            // A wrong type (ClassCastException) or an extra that cannot be unmarshalled
            // (BadParcelableException): the intent comes from another app and has no list.
            e.logFailure("IntentPath", "Cannot read the path list of an intent")
            null
        }
        paths?.takeIfNotEmpty()?.let { return it }
        return listOfNotNull(extraPath)
    }
    set(value) {
        // We cannot put Path into intent here, otherwise we will crash other apps unmarshalling it.
        putExtra(EXTRA_PATH_URIS, value.map { it.toUri().toString() }.toTypedArray())
    }
