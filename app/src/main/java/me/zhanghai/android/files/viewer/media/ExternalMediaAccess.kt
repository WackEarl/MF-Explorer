/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.content.ContentResolver
import android.net.Uri
import me.zhanghai.android.files.file.isFileProviderUri

/**
 * Whether the video or audio player may open [uri] for a call from another app, which starts it
 * through its exported alias. Another app must not get this app to play a file that it cannot read
 * itself, using this app's access to all files. It gets no `file:` URI, which has no access check
 * at all, and so no path of this app's own storage, and no URI of this app's own file provider:
 * the caller of such a start cannot be identified reliably, so its grant cannot be checked, and
 * this app reads its own provider without a grant check anyway. A URI of another app's provider is
 * opened through that provider, which checks the grant. A start by this app itself goes through
 * the non-exported component and may play anything this app can read.
 */
internal fun isMediaUriAllowedFromOtherApp(uri: Uri): Boolean =
    uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.isFileProviderUri
