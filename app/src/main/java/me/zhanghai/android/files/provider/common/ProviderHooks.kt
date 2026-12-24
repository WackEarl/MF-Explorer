/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.os.storage.StorageVolume
import java8.nio.file.Path
import me.zhanghai.android.files.provider.root.RootStrategy

/**
 * What the providers need from the layers above them (review #217, A-3). Set by the app at
 * startup, in tests in the setup. The defaults are the defaults of the settings they stand for.
 *
 * The helper process of root and Shizuku does not run the app startup, so the hooks keep their
 * defaults there.
 */
object ProviderHooks {
    /** The root strategy; [RootStrategy.AUTOMATIC] by default. */
    @Volatile
    var rootStrategy: () -> RootStrategy = { RootStrategy.AUTOMATIC }

    /** The name of the charset for the file names in archives; `UTF-8` by default. */
    @Volatile
    var archiveFileNameEncoding: () -> String = { "UTF-8" }

    /**
     * The storage volumes of the device; empty by default. An empty list makes
     * `LinuxPath.isRootRequired` always `true` (`none` over an empty list holds), so a test that
     * does not set this hook gets the root provider under [RootStrategy.AUTOMATIC]: tests over
     * Linux paths set this hook or the strategy [RootStrategy.NEVER].
     */
    @Volatile
    var storageVolumes: () -> List<StorageVolume> = { emptyList() }

    /**
     * Whether a path is a trash folder or lies inside one. By default only by the structure of
     * the path ([TrashPathDefaults]), without the settings.
     *
     * Known limit: in the helper process of root and Shizuku a custom storage root (a
     * `DeviceStorage` with its own path from the settings) is not recognised, so a search there
     * also searches the trash of such a storage. In the app process all roots count.
     */
    @Volatile
    var isInTrash: (Path) -> Boolean = { TrashPathDefaults.isInTrash(it) }
}
