/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs

import me.zhanghai.android.files.provider.nfs.client.Authority
import me.zhanghai.android.files.provider.nfs.client.NfsStat
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NfsFileAttributesTest {
    @Test
    fun nonsenseDatesCanBeConvertedToMilliseconds() {
        val fileSystem = NfsFileSystemProvider.getOrNewFileSystem(
            Authority("10.0.2.2", Authority.PORTMAPPER, "/dates-test", 1000, 1000)
        )
        fileSystem.use {
            // Index 5 is the access time, index 7 the modification time.
            val values = LongArray(13).apply {
                this[5] = Long.MIN_VALUE
                this[7] = Long.MAX_VALUE
            }
            val attributes = NfsFileAttributes.from(NfsStat(values), it.getPath("/file"))
            assertEquals(Long.MAX_VALUE / 1000 * 1000, attributes.lastModifiedTime().toMillis())
            assertEquals(Long.MIN_VALUE / 1000 * 1000, attributes.lastAccessTime().toMillis())
        }
    }
}
