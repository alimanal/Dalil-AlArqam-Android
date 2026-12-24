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
 * Producers parse and normalize source rows only. They never receive a DAO or database handle.
 * The bounded chunk channel applies back-pressure; exactly one consumer owns SQLCipher writes,
 * duplicate-index mutation, durable task checkpoints, and WorkManager progress publication.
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

        // Exactly one consumer owns the stream and serializes every caller-supplied write.
        val consumerJob = launch(Dispatchers.IO) {
            for (chunk in chunkQueue) consume(chunk)
        }

        val producerJobs = List(PRODUCER_COUNT) {
            launch(Dispatchers.IO) {
                producerSemaphore.withPermit {
                    for (item in itemQueue) {
                        // A producer exception is propagated to the owning scope. The worker's
                        // file parser converts expected per-file read errors to terminal chunks.
                        producer(item) { chunk -> chunkQueue.send(chunk) }
                    }
                }
            }
        }

        try {
            for (item in items) itemQueue.send(item)
            itemQueue.close()
            producerJobs.joinAll()
        } finally {
            // Always release the consumer, including producer failures and cancellation.
            // Closing the chunk channel from finally prevents a reader waiting forever for EOF.
            itemQueue.close()
            chunkQueue.close()
        }

        consumerJob.join()
    }
}
