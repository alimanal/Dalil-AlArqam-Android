package com.example

import com.example.security.DeferredCountingOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class DeferredCountingOutputStreamTests {

    @Test
    fun doesNotOpenDestinationUntilFirstNonEmptyWrite() {
        var openCount = 0
        val bytes = ByteArrayOutputStream()
        val output = DeferredCountingOutputStream {
            openCount++
            bytes
        }

        output.flush()
        output.close()

        assertEquals("Empty or failed exports must not open/truncate the destination.", 0, openCount)
        assertEquals(0L, output.bytesWritten)
        assertEquals(0, bytes.size())
    }

    @Test
    fun opensDestinationOnceAndCountsOnlySuccessfullyWrittenBytes() {
        var openCount = 0
        val bytes = ByteArrayOutputStream()
        val output = DeferredCountingOutputStream {
            openCount++
            bytes
        }

        output.write(byteArrayOf(1, 2, 3))
        output.write(4)
        output.flush()
        output.close()

        assertEquals(1, openCount)
        assertEquals(4L, output.bytesWritten)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), bytes.toByteArray())
    }
}
