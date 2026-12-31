package com.example.domain.importer

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Processes independent external SQLite sources with a strict concurrency ceiling.
 * Each file owns its SAF staging, schema inspection and native-index validation; metadata
 * writes remain protected by the repository's Room DAOs.
 */
internal suspend fun <T, R> Iterable<T>.mapWithConcurrencyLimit(
    maxConcurrency: Int = 4,
    transform: suspend (T) -> R
): List<R> {
    require(maxConcurrency > 0) { "Concurrency limit must be positive." }
    val semaphore = Semaphore(maxConcurrency)
    return coroutineScope {
        map { item ->
            async {
                semaphore.withPermit { transform(item) }
            }
        }.awaitAll()
    }
}
