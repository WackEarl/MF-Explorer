package me.zhanghai.android.files.provider.linux

import me.zhanghai.android.files.provider.common.PosixGroup
import me.zhanghai.android.files.provider.common.PosixUser
import me.zhanghai.android.files.provider.linux.syscall.StructStat
import me.zhanghai.android.files.provider.linux.syscall.StructTimespec
import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.junit.Assert.assertNotEquals
import org.junit.Test

@RunWith(RobolectricTestRunner::class)
class LinuxFileAttributesEqualityTest {
    private fun stat(size: Long = 423, mtimeNanos: Long = 0) = StructStat(
        st_dev = 1, st_ino = 42, st_mode = 0x81A4, st_nlink = 1, st_uid = 1000, st_gid = 1000,
        st_rdev = 0, st_size = size, st_blksize = 4096, st_blocks = 8,
        st_atim = StructTimespec(1_700_000_000, 0),
        st_mtim = StructTimespec(1_700_000_000, mtimeNanos),
        st_ctim = StructTimespec(1_700_000_000, 0)
    )

    private fun attributes(stat: StructStat) = LinuxFileAttributes.from(
        stat, PosixUser(1000, null), PosixGroup(1000, null), null
    )

    @Test
    fun twoReadsOfAnUnchangedFileAreEqual() {
        val first = attributes(stat())
        val second = attributes(stat())
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
    }

    @Test
    fun aChangedFileIsNotEqual() {
        assertNotEquals(attributes(stat()), attributes(stat(size = 424)))
        assertNotEquals(attributes(stat()), attributes(stat(mtimeNanos = 5)))
    }
}
