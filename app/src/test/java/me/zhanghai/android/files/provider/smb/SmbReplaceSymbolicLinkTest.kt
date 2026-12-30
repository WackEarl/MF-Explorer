package me.zhanghai.android.files.provider.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java8.nio.file.AccessDeniedException
import java8.nio.file.FileAlreadyExistsException
import me.zhanghai.android.files.provider.smb.client.ClientException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SmbReplaceSymbolicLinkTest {
    private var creates = 0
    private var deletes = 0

    @Test
    fun replacesExistingTarget() {
        replace(true) { if (creates == 1) throw error(NtStatus.STATUS_OBJECT_NAME_COLLISION) }

        assertEquals(1, deletes)
        assertEquals(2, creates)
    }

    @Test
    fun keepsExistingTargetWithoutReplace() {
        assertThrows(FileAlreadyExistsException::class.java) {
            replace(false) { throw error(NtStatus.STATUS_OBJECT_NAME_COLLISION) }
        }

        assertEquals(0, deletes)
        assertEquals(1, creates)
    }

    @Test
    fun reportsFailureOfSecondCreate() {
        assertThrows(AccessDeniedException::class.java) {
            replace(true) {
                throw error(
                    if (creates == 1) {
                        NtStatus.STATUS_OBJECT_NAME_COLLISION
                    } else {
                        NtStatus.STATUS_ACCESS_DENIED
                    }
                )
            }
        }

        assertEquals(1, deletes)
        assertEquals(2, creates)
    }

    private fun replace(replaceExisting: Boolean, onCreate: () -> Unit) {
        SmbCopyMove.createSymbolicLinkReplacing(
            "target", replaceExisting,
            {
                ++creates
                onCreate()
            },
            { ++deletes }
        )
    }

    private fun error(status: NtStatus): ClientException =
        ClientException(
            SMBApiException(status.value, SMB2MessageCommandCode.SMB2_CREATE, null)
        )
}
