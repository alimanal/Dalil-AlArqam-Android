package com.example.domain.sms

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Bounded fan-out / single-consumer pipeline for staged SMS imports.
 *
 * Producers may parse and normalize source rows concurrently. The bounded chunk channel
 * applies back-pressure, while the single consumer serializes all SQLCipher mutations and
 * duplicate-index updates.
 */
internal object SmsArchiveParallelBatchPipeline {
    const val PRODUCER_COUNT = 4
    const val CHANNEL_CAPACITY = 8

    suspend fun <T, C> run(
        items: List<T>,
        producer: suspend (T, suspend (C) -> Unit) -> Unit,
        consume: suspend (C) -> Unit
    ) = coroutineScope {
        val itemQueue = Channel<T>(Channel.UNLIMITED)
        val chunkQueue = Channel<C>(CHANNEL_CAPACITY)
        val producerSemaphore = Semaphore(PRODUCER_COUNT)

        // Exactly one consumer owns the chunk stream and therefore all database writes.
        val consumerJob = launch(Dispatchers.IO) {
            for (chunk in chunkQueue) consume(chunk)
        }

        val producerJobs = List(PRODUCER_COUNT) {
            launch(Dispatchers.IO) {
                producerSemaphore.withPermit {
                    for (item in itemQueue) {
                        producer(item) { chunk -> chunkQueue.send(chunk) }
                    }
                }
            }
        }

        try {
            items.forEach { itemQueue.send(it) }
        } finally {
            itemQueue.close()
        }

        producerJobs.joinAll()
        chunkQueue.close()
        consumerJob.join()
    }
}
