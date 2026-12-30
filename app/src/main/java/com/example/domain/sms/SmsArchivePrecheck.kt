package com.example.domain.sms

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger


/**
 * Adapts SAF streams that occasionally return zero from a non-empty bulk read.
 * It retries the same full-size buffer with a thread yield and fails after a small bounded
 * number of consecutive zero reads; it never degrades a large file into byte-at-a-time I/O.
 */
internal class SmsProgressInputStream(private val source: InputStream) : InputStream() {
    override fun read(): Int = source.read()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        SmsArchivePrecheck.readChunkWithProgress(source, buffer, offset, length)

    override fun close() = source.close()
}

/**
 * Small orchestration helpers shared by the SMS precheck path and deterministic unit tests.
 */
internal object SmsArchivePrecheck {
    /**
     * Retry transient zero-byte bulk reads against the same caller-sized buffer.
     * A provider that never makes progress fails explicitly after eight attempts rather
     * than forcing a multi-megabyte workbook through millions of single-byte reads.
     *
     * Returns a positive byte count or -1 for EOF; it never returns 0 for a non-empty buffer.
     */
    private const val MAX_CONSECUTIVE_ZERO_BULK_READS = 8

    fun readChunkWithProgress(
        input: InputStream,
        buffer: ByteArray,
        offset: Int = 0,
        length: Int = buffer.size
    ): Int {
        require(offset >= 0 && length >= 0 && offset <= buffer.size - length) {
            "نطاق مخزن نسخ SMS غير صالح."
        }
        if (length == 0) return 0

        var zeroReadCount = 0
        while (true) {
            val count = input.read(buffer, offset, length)
            if (count != 0) return count

            zeroReadCount++
            if (zeroReadCount >= MAX_CONSECUTIVE_ZERO_BULK_READS) {
                throw java.io.IOException(
                    "مصدر SAF لم يحرز تقدماً بعد $MAX_CONSECUTIVE_ZERO_BULK_READS قراءات كتلية متتالية."
                )
            }
            // SAF providers occasionally report a transient zero for a non-empty read.
            // Yield and retry the same full buffer; never degrade a whole file into byte reads.
            Thread.yield()
        }
    }

    /**
     * A strict MATCH sample is already classified and contains the exact worksheet location.
     * Reuse it for preview rather than opening and parsing the same XLSX for a second time.
     */
    fun matchedPreviewSample(
        inspection: SmsTemplatePeekInspection?
    ): Triple<String, String?, List<SmsRawSpreadsheetRow>>? =
        inspection
            ?.takeIf {
                it.result == SmsTemplatePeekResult.MATCH && it.sampleRows.isNotEmpty()
            }
            ?.let {
                Triple(
                    it.sheetName?.takeIf(String::isNotBlank) ?: "ورقة 1",
                    it.sheetEntryPath,
                    it.sampleRows
                )
            }
    /**
     * NO_MATCH skips staging entirely. INDETERMINATE conservatively falls back to the regular
     * staged reader so an unusual but valid workbook is never rejected on an incomplete peek.
     */
    suspend fun <T> stageIfAccepted(
        peek: suspend () -> SmsTemplatePeekResult,
        stage: suspend () -> T
    ): T? = when (peek()) {
        SmsTemplatePeekResult.NO_MATCH -> null
        SmsTemplatePeekResult.MATCH,
        SmsTemplatePeekResult.INDETERMINATE -> stage()
    }

    /**
     * Runs a fixed worker pool and writes results into source-indexed slots, preserving input
     * order without allocating one Deferred per selected file.
     */
    suspend fun <T, R> mapOrderedWithLimit(
        items: List<T>,
        maxParallelism: Int = 4,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        transform: suspend (T) -> R
    ): List<R> {
        require(maxParallelism > 0) { "حد التوازي يجب أن يكون موجباً." }
        if (items.isEmpty()) return emptyList()
        return coroutineScope {
            // Keep only maxParallelism worker coroutines alive. Creating one Deferred per
            // source file made a 20k-file folder allocate 20k coroutines before work began.
            val nextIndex = AtomicInteger(0)
            val results = arrayOfNulls<Any?>(items.size)
            val workers = minOf(maxParallelism, items.size)
            List(workers) {
                async(dispatcher) {
                    while (true) {
                        val index = nextIndex.getAndIncrement()
                        if (index >= items.size) break
                        results[index] = transform(items[index])
                    }
                }
            }.awaitAll()
            @Suppress("UNCHECKED_CAST")
            results.map { it as R }
        }
    }
}


/** Row totals exposed to WorkManager progress; all counters are monotonic for one worker run. */
internal data class SmsArchiveProgressSnapshot(
    val totalRows: Long = 0L,
    val importedRows: Long = 0L,
    val duplicateRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L
)

/** Clamps concurrent task aggregates to high-water marks before the sole consumer publishes them. */
internal class SmsArchiveMonotonicProgress(
    initial: SmsArchiveProgressSnapshot = SmsArchiveProgressSnapshot()
) {
    private var highWater = initial

    @Synchronized
    fun update(candidate: SmsArchiveProgressSnapshot): SmsArchiveProgressSnapshot {
        highWater = SmsArchiveProgressSnapshot(
            totalRows = maxOf(highWater.totalRows, candidate.totalRows),
            importedRows = maxOf(highWater.importedRows, candidate.importedRows),
            duplicateRows = maxOf(highWater.duplicateRows, candidate.duplicateRows),
            excludedRows = maxOf(highWater.excludedRows, candidate.excludedRows),
            invalidRows = maxOf(highWater.invalidRows, candidate.invalidRows),
            reviewRows = maxOf(highWater.reviewRows, candidate.reviewRows)
        )
        return highWater
    }
}
