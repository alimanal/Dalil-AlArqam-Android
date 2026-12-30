package com.example.domain.sms

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Copies one SAF stream into app-private staging.
 *
 * The permit is acquired before either provider open or timeout starts, so time waiting
 * behind other DocumentsProvider operations is never charged to an individual file.
 * Provider reads and local writes stay chunked at 64 KiB; no single-byte fallback is used.
 */
internal object SmsSafStagingCopy {
    const val BUFFER_SIZE_BYTES = 64 * 1024
    const val DEFAULT_OPEN_TIMEOUT_MS = 30_000L
    const val DEFAULT_COPY_TIMEOUT_MS = 30_000L

    data class Result(
        val bytesCopied: Long,
        val sha256: String,
        val queueWaitMs: Long,
        val openElapsedMs: Long,
        val copyElapsedMs: Long
    )

    suspend fun copy(
        semaphore: Semaphore,
        openInputStream: suspend () -> InputStream?,
        destination: File,
        maxBytes: Long,
        openTimeoutMs: Long = DEFAULT_OPEN_TIMEOUT_MS,
        copyTimeoutMs: Long = DEFAULT_COPY_TIMEOUT_MS,
        reserveAdditionalBytes: (Long) -> Unit = {}
    ): Result {
        require(maxBytes > 0L) { "حد حجم ملف النسخ المرحلي يجب أن يكون موجباً." }
        require(openTimeoutMs > 0L) { "مهلة فتح مصدر SAF يجب أن تكون موجبة." }
        require(copyTimeoutMs > 0L) { "مهلة نسخ SAF يجب أن تكون موجبة." }

        val queuedAtNanos = System.nanoTime()
        return semaphore.withPermit {
            val permitAcquiredNanos = System.nanoTime()
            val openStartedNanos = permitAcquiredNanos
            val input = withTimeout(openTimeoutMs) { openInputStream() }
                ?: throw IOException("تعذر فتح تدفق ملف SAF للنسخ المرحلي.")
            val openElapsedMs = (System.nanoTime() - openStartedNanos) / 1_000_000L
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            var copyStartedNanos = 0L

            withTimeout(copyTimeoutMs) {
                input.use { source ->
                    destination.parentFile?.let { parent ->
                        if (!parent.exists() && !parent.mkdirs()) {
                            throw IOException("تعذر إنشاء مجلد الملفات المرحلية.")
                        }
                    }
                    FileOutputStream(destination).use { output ->
                        // The copy deadline is created only after a provider permit, input
                        // stream, and local output stream have all been acquired.
                        copyStartedNanos = System.nanoTime()
                        val buffer = ByteArray(BUFFER_SIZE_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = runInterruptible(Dispatchers.IO) {
                                SmsArchivePrecheck.readChunkWithProgress(source, buffer)
                            }
                            if (count < 0) break
                            if (count == 0) {
                                throw IOException("توقف نسخ ملف SAF دون إحراز تقدم.")
                            }

                            totalBytes += count.toLong()
                            if (totalBytes > maxBytes) {
                                throw IOException("تجاوز ملف SAF الحد الأقصى المسموح به للنسخ المرحلي.")
                            }
                            reserveAdditionalBytes(count.toLong())
                            digest.update(buffer, 0, count)
                            runInterruptible(Dispatchers.IO) {
                                output.write(buffer, 0, count)
                            }
                        }
                        runInterruptible(Dispatchers.IO) { output.flush() }
                    }
                }
            }

            val copyElapsedMs = if (copyStartedNanos == 0L) {
                0L
            } else {
                (System.nanoTime() - copyStartedNanos) / 1_000_000L
            }
            Result(
                bytesCopied = totalBytes,
                sha256 = digest.digest().joinToString("") { byte ->
                    (byte.toInt() and 0xff).toString(16).padStart(2, '0')
                },
                queueWaitMs = (permitAcquiredNanos - queuedAtNanos) / 1_000_000L,
                openElapsedMs = openElapsedMs,
                copyElapsedMs = copyElapsedMs
            )
        }
    }

    data class StageAndInspection<T>(
        val copy: Result,
        val inspection: T
    )

    /**
     * Shared production stage-and-inspect path. The permit is released by [copy]
     * before [inspectStaged] runs, so ZIP/XML preview work never occupies a provider slot.
     */
    suspend fun <T> stageAndInspect(
        semaphore: Semaphore,
        openInputStream: suspend () -> InputStream?,
        destination: File,
        maxBytes: Long,
        openTimeoutMs: Long = DEFAULT_OPEN_TIMEOUT_MS,
        copyTimeoutMs: Long = DEFAULT_COPY_TIMEOUT_MS,
        reserveAdditionalBytes: (Long) -> Unit = {},
        inspectStaged: suspend (File) -> T
    ): StageAndInspection<T> {
        val copied = copy(
            semaphore = semaphore,
            openInputStream = openInputStream,
            destination = destination,
            maxBytes = maxBytes,
            openTimeoutMs = openTimeoutMs,
            copyTimeoutMs = copyTimeoutMs,
            reserveAdditionalBytes = reserveAdditionalBytes
        )
        return StageAndInspection(
            copy = copied,
            inspection = inspectStaged(destination)
        )
    }

}
