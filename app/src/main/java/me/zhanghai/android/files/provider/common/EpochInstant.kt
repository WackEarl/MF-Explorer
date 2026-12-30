/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.time.Instant

private const val MIN_SECOND = Long.MIN_VALUE / 1000
private const val MAX_SECOND = Long.MAX_VALUE / 1000

/**
 * The instant for a timestamp from an archive or a file system, which may be nonsense: it is limited
 * to what [Instant.toEpochMilli] can represent.
 */
fun epochInstant(seconds: Long, nanos: Long): Instant {
    val instant = Instant.ofEpochSecond(seconds.coerceIn(MIN_SECOND, MAX_SECOND), nanos)
    return when {
        instant.epochSecond >= MAX_SECOND -> Instant.ofEpochSecond(MAX_SECOND)
        instant.epochSecond <= MIN_SECOND -> Instant.ofEpochSecond(MIN_SECOND)
        else -> instant
    }
}
