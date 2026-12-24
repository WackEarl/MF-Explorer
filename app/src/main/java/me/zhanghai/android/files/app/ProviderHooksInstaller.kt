/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import me.zhanghai.android.files.provider.common.ProviderHooks
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.util.valueCompat

/** Gives the providers what they read from the settings and the storages. */
internal fun installProviderHooks() {
    ProviderHooks.rootStrategy = { Settings.ROOT_STRATEGY.valueCompat }
    ProviderHooks.archiveFileNameEncoding = { Settings.ARCHIVE_FILE_NAME_ENCODING.valueCompat }
    ProviderHooks.storageVolumes = { StorageVolumeListLiveData.valueCompat }
    ProviderHooks.isInTrash = { TrashLocations.isInTrash(it) }
}
