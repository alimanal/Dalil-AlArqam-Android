package com.example.domain.sms

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.atomic.AtomicInteger

/**
 * Small orchestration helpers shared by the SMS precheck path and deterministic unit tests.
 */
internal object SmsArchivePrecheck {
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
     * Runs a bounded pool while preserving source order in the returned results (awaitAll keeps
     * the original Deferred order even when individual inspections finish out of order).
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
