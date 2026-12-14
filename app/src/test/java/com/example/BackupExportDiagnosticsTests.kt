package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.security.BackupExportDiagnostics
import com.example.security.describeBackupWorkStopReason
import com.example.security.describeFatalBackupWorkerError
import androidx.work.WorkInfo
import com.example.security.DeferredCountingOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BackupExportDiagnosticsTests {
    @Test
    fun notStoppedSentinelIsNotPresentedAsAnAndroidStopCause() {
        assertEquals(-256, WorkInfo.STOP_REASON_NOT_STOPPED)
        val explanation = describeBackupWorkStopReason(WorkInfo.STOP_REASON_NOT_STOPPED)
        assertTrue(explanation.contains("لا يسجل إيقاف العامل"))
        assertTrue(explanation.contains("ليس سبباً لفشل التصدير"))
    }

    @Test
    fun fatalOutOfMemoryDiagnosticIncludesLastHeapCheckpoint() {
        val fatal = OutOfMemoryError("Failed to allocate 1048576 bytes with 65536 free bytes")
        val message = describeFatalBackupWorkerError(
            fatal,
            heapUsedBytes = 256L * 1024L * 1024L,
            heapMaxBytes = 512L * 1024L * 1024L
        )
        assertTrue(message.contains("نفدت ذاكرة التطبيق"))
        assertTrue(message.contains("256 من 512 ميغابايت"))
        assertTrue(message.contains("Failed to allocate 1048576 bytes"))
    }

    @Test
    fun checkpointSurvivesRecreatingDiagnosticsReaderAfterInterruptedWorker() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workId = UUID.randomUUID()
        BackupExportDiagnostics(context).record(workId, "RUNNING", "كتابة الملف إلى موفر المستندات", 4096L, 16384L)
        BackupExportDiagnostics(context).record(workId, "STOPPED_BY_WORK_MANAGER", "توقف أثناء الكتابة", 4096L, 16384L, "تم إيقاف العامل", "WorkManagerStop")
        assertEquals(workId, BackupExportDiagnostics(context).latestWorkId())
        val restored = BackupExportDiagnostics(context).read(workId)
        assertNotNull(restored)
        assertEquals("STOPPED_BY_WORK_MANAGER", restored?.state)
        assertEquals("توقف أثناء الكتابة", restored?.stage)
        assertEquals(4096L, restored?.done)
        assertEquals(16384L, restored?.total)
        assertEquals("WorkManagerStop", restored?.errorClass)
    }

    @Test
    fun providerWriteInterruptionPropagatesAndCannotBeMistakenForSuccessfulBackup() {
        var providerClosed = false
        val providerLikeStream = object : OutputStream() {
            private var remaining = 32
            override fun write(value: Int) {
                if (remaining <= 0) throw IOException("simulated document provider stopped writing")
                remaining--
            }
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                val accepted = minOf(length, remaining)
                remaining -= accepted
                if (accepted != length) throw IOException("simulated document provider stopped writing")
            }
            override fun close() { providerClosed = true }
        }
        val destination = DeferredCountingOutputStream { providerLikeStream }
        val failure = runCatching { destination.use { it.write(ByteArray(256) { 0x5a.toByte() }) } }.exceptionOrNull()
        assertTrue("Provider interruption must propagate to the worker.", failure is IOException)
        assertTrue("Provider stream must close after interruption.", providerClosed)
        assertEquals("Partial writes must not be reported as a complete export.", 0L, destination.bytesWritten)
    }
}
