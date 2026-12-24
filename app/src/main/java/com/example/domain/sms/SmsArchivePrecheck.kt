package com.example.domain.sms

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
            val semaphore = Semaphore(maxParallelism)
            items.map { item ->
                async(dispatcher) {
                    semaphore.withPermit { transform(item) }
                }
            }.awaitAll()
        }
    }
}
