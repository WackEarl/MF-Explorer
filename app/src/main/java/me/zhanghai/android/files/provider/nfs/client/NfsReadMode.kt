/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import me.zhanghai.android.files.provider.common.AbstractFileByteChannel.Companion.DEFAULT_READ_BLOCK_SIZE

private const val SMALL_BLOCK_SIZE = 256 * 1024

/**
 * How a channel reads. [nativeValue] is PIPE_READ_* in nfs-pipe-depth.h; [blockSize] is the bytes
 * per READ.
 */
internal enum class NfsReadMode(val nativeValue: Int, val blockSize: Int) {
    /** One synchronous READ outside the pipeline, giving way to a waiting listing. */
    THUMBNAIL(0, SMALL_BLOCK_SIZE),
    /** Read-ahead once a file is clearly being read to its end, e.g. a copy. */
    BULK(1, DEFAULT_READ_BLOCK_SIZE),
    /** Read-ahead that starts early and keeps little in flight, for the viewers. */
    VIEWER(2, SMALL_BLOCK_SIZE)
}
