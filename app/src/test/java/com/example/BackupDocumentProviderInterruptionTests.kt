package com.example

import com.example.security.DeferredCountingOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Verifies failure propagation at the OutputStream boundary used by SAF document providers.
 *
 * Robolectric's ParcelFileDescriptor.createPipe() implementation does not consistently
 * reproduce the native broken-pipe error after a reader closes its descriptor. This
 * deterministic provider stream accepts a prefix and then fails subsequent writes,
 * exercising the backup export stream without relying on host pipe scheduling.
 */
class BackupDocumentProviderInterruptionTests {
    @Test
    fun providerFailureAfterPartialWritePropagatesToBackupStream() {
        val acceptedBytes = ByteArrayOutputStream()
        val destination = DeferredCountingOutputStream {
            object : OutputStream() {
                override fun write(value: Int) {
                    if (acceptedBytes.size() >= 256) {
                        throw IOException("document provider closed the destination")
                    }
                    acceptedBytes.write(value)
                }

                override fun write(buffer: ByteArray, offset: Int, length: Int) {
                    if (length == 0) return
                    if (acceptedBytes.size() + length > 256) {
                        throw IOException("document provider closed the destination")
                    }
                    acceptedBytes.write(buffer, offset, length)
                }
            }
        }

        destination.write(ByteArray(256) { 0x6d.toByte() })
        val failure = runCatching {
            destination.write(ByteArray(4 * 1024 * 1024) { 0x6d.toByte() })
        }.exceptionOrNull()

        assertTrue(
            "A document provider failure after a successful prefix must fail the backup write.",
            failure is IOException
        )
        assertEquals("Only the prefix should have reached the destination.", 256, acceptedBytes.size())
        assertEquals("The stream should report the successfully completed prefix.", 256L, destination.bytesWritten)
        destination.close()
    }
}
