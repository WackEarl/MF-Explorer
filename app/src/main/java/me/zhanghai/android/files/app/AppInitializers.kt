/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import java8.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import me.zhanghai.android.files.filejob.OpenCache
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.trash.TrashRoots
import me.zhanghai.android.files.trash.TrashStore
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore

import android.os.Build
import android.webkit.WebView
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.coil.initializeCoil
import me.zhanghai.android.files.coil.observeRemoteImageDiskCache
import me.zhanghai.android.files.filejob.fileJobNotificationTemplate
import me.zhanghai.android.files.filelist.PreviousProcessExit
import me.zhanghai.android.files.filelist.observeOpenTabsPersistence
import me.zhanghai.android.files.ftpserver.ftpServerServiceNotificationTemplate
import me.zhanghai.android.files.hiddenapi.HiddenApi
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.RemoteConnectionInvalidator
import me.zhanghai.android.files.provider.nfs.client.NfsNetworkMonitor
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.FtpServerAuthenticator
import me.zhanghai.android.files.storage.SftpServerAuthenticator
import me.zhanghai.android.files.storage.SmbServerAuthenticator
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.storage.WebDavServerAuthenticator
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.provider.ftp.client.Client as FtpClient
import me.zhanghai.android.files.provider.sftp.client.Client as SftpClient
import me.zhanghai.android.files.provider.smb.client.Client as SmbClient
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient

val appInitializers = listOf(
    ::disableHiddenApiChecks,
    ::initializeWebViewDebugging,
    ::initializeCoil,
    ::initializeFileSystemProviders,
    ::upgradeApp,
    ::initializeLiveDataObjects,
    ::initializeCustomTheme,
    ::initializeNightMode,
    ::createNotificationChannels,
    ::updatePinnedShortcuts,
    ::autoEmptyTrash,
    ::preloadPlaybackPositions,
    ::cleanOpenCache
)

private fun disableHiddenApiChecks() {
    HiddenApi.disableHiddenApiChecks()
}

private fun initializeWebViewDebugging() {
    if (BuildConfig.DEBUG) {
        WebView.setWebContentsDebuggingEnabled(true)
    }
}

private fun initializeFileSystemProviders() {
    FileSystemProviders.install()
    FileSystemProviders.overflowWatchEvents = true
    FtpClient.authenticator = FtpServerAuthenticator
    SftpClient.authenticator = SftpServerAuthenticator
    SmbClient.authenticator = SmbServerAuthenticator
    WebDavClient.authenticator = WebDavServerAuthenticator
    NfsNetworkMonitor.register(application)
    RemoteConnectionInvalidator.register(application)
}

private fun initializeLiveDataObjects() {
    // Force initialization of LiveData objects so that it won't happen on a background thread.
    // Must stay after the file-system providers are installed: the defaults call Paths.get.
    StorageVolumeListLiveData.value
    Settings.FILE_LIST_DEFAULT_DIRECTORY.value
    observeRemoteImageDiskCache()
    observeOpenTabsPersistence()
    PreviousProcessExit.logAtStartup()
}

private fun initializeCustomTheme() {
    CustomThemeHelper.initialize(application)
}

private fun initializeNightMode() {
    NightModeHelper.initialize(application)
}

private fun createNotificationChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        notificationManager.createNotificationChannels(
            listOf(
                backgroundActivityStartNotificationTemplate.channelTemplate,
                fileJobNotificationTemplate.channelTemplate,
                ftpServerServiceNotificationTemplate.channelTemplate
            ).map { it.create(application) }
        )
    }
}

// The video player reads a saved position in onCreate; loading the file here keeps that read
// off the disk on the main thread.
private fun preloadPlaybackPositions() {
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        PlaybackPositionStore.getInstance(application).preload()
    }
}

/**
 * Deletes items that stayed in the trash longer than the configured number of days. It compares
 * the stored deletion times with the current wall clock time, so it also catches up after the app
 * has not run for a long time; an item deleted "in the future" stays. No background service is
 * kept for this. Only local roots are handled here: the trash of a network root is emptied when
 * its trash view is opened.
 */
private fun autoEmptyTrash() {
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        val days = Settings.TRASH_AUTO_EMPTY_DAYS.valueCompat
        if (days <= 0) {
            return@launch
        }
        // The storages of the settings and the drawer, plus every storage root on which
        // something was moved to the trash, for example a share opened only by its path.
        val roots = LinkedHashSet<Path>()
        TrashLocations.trashStorages(application).mapTo(roots) { it.root }
        roots.addAll(TrashRoots.remembered())
        for (root in roots.filter(TrashLocations::isLocalRoot)) {
            try {
                TrashStore(root).autoEmpty(days)
            } catch (e: Exception) {
                e.logFailure("Trash", "Cannot auto-empty the trash")
            }
        }
    }
}

/**
 * Deletes the copies that "Open with" left in the cache more than a day ago. It runs in the
 * background and does not touch what a running "Open with" has just put there.
 */
private fun cleanOpenCache() {
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try {
            for (directory in OpenCache.directories(application)) {
                OpenCache.clean(directory)
            }
        } catch (e: Exception) {
            e.logFailure("OpenCache", "Cannot clean the cache of open with")
        }
    }
}

private fun updatePinnedShortcuts() {
    me.zhanghai.android.files.filelist.PinnedShortcutMigration.updatePinnedShortcuts(application)
}
