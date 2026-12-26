package com.example.domain.sms

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bounded fan-out / single-consumer pipeline for staged SMS imports.
 *
 * Producers may parse and normalize source rows concurrently. A fixed worker set pulls from
 * the immutable input list by index, while the bounded chunk channel applies back-pressure.
 * The single consumer serializes all SQLCipher mutations.
 */
internal object SmsArchiveParallelBatchPipeline {
    const val PRODUCER_COUNT = 4
    const val CHANNEL_CAPACITY = 8

    suspend fun <T, C> run(
        items: List<T>,
        producer: suspend (T, suspend (C) -> Unit) -> Unit,
        consume: suspend (C) -> Unit
    ) = coroutineScope {
        val chunkQueue = Channel<C>(CHANNEL_CAPACITY)
        val nextItemIndex = AtomicInteger(0)

        // Exactly one consumer owns the chunk stream and therefore all database writes.
        val consumerJob = launch(Dispatchers.IO) {
            for (chunk in chunkQueue) consume(chunk)
        }

        val producerJobs = List(minOf(PRODUCER_COUNT, items.size)) {
            launch(Dispatchers.IO) {
                while (true) {
                    val index = nextItemIndex.getAndIncrement()
                    if (index >= items.size) break
                    producer(items[index]) { chunk -> chunkQueue.send(chunk) }
                }
            }
        }

        try {
            producerJobs.joinAll()
        } finally {
            // Close even when a producer or the consumer fails. coroutineScope still
            // propagates the original failure and cancels sibling jobs.
            chunkQueue.close()
        }
        consumerJob.join()
    }
}
