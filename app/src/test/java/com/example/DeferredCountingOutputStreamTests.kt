package com.example

import com.example.security.DeferredCountingOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class DeferredCountingOutputStreamTests {

    @Test
    fun openingIsDeferredUntilTheFirstNonEmptyWrite() {
        var opened = false
        val destination = ByteArrayOutputStream()
        val stream = DeferredCountingOutputStream {
            opened = true
            destination
        }

        stream.flush()
        stream.write(ByteArray(0))
        assertFalse("A selected but unused destination must remain unopened.", opened)
        assertEquals(0L, stream.bytesWritten)

        stream.write(byteArrayOf(1, 2, 3))
        assertTrue(opened)
        assertEquals(3L, stream.bytesWritten)
        assertArrayEquals(byteArrayOf(1, 2, 3), destination.toByteArray())
        stream.close()
    }

    @Test
    fun closeBeforeFirstWriteDoesNotCreateAnEmptyDestination() {
        var opened = false
        val stream = DeferredCountingOutputStream {
            opened = true
            ByteArrayOutputStream()
        }

        stream.close()

        assertFalse("Closing an unused stream must not create a zero-byte file.", opened)
        assertEquals(0L, stream.bytesWritten)
    }

    @Test
    fun failedUnderlyingWriteDoesNotIncreaseTheReportedByteCount() {
        val stream = DeferredCountingOutputStream {
            object : OutputStream() {
                override fun write(value: Int) {
                    throw IOException("simulated destination write failure")
                }
            }
        }

        val failure = runCatching { stream.write(7) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(0L, stream.bytesWritten)
        stream.close()
    }

    @Test
    fun writesAfterCloseFailInsteadOfReopeningTheDestination() {
        var openCount = 0
        val stream = DeferredCountingOutputStream {
            openCount++
            ByteArrayOutputStream()
        }

        stream.close()
        val failure = runCatching { stream.write(1) }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertEquals(0, openCount)
        assertEquals(0L, stream.bytesWritten)
    }
}
