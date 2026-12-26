package com.example.domain.sms

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class SmsArchiveParallelBatchPipelineTest {

    @Test
    fun deliversEveryChunkThroughOneSerialConsumer() = runBlocking {
        val consumed = Collections.synchronizedList(mutableListOf<Int>())
        val activeConsumers = AtomicInteger(0)
        val maximumConcurrentConsumers = AtomicInteger(0)

        withTimeout(TEST_TIMEOUT_MS) {
            SmsArchiveParallelBatchPipeline.run(
                items = (0 until ITEM_COUNT).toList(),
                producer = { item, emit ->
                    repeat(CHUNKS_PER_ITEM) { chunk -> emit(item * CHUNKS_PER_ITEM + chunk) }
                },
                consume = { chunk ->
                    val active = activeConsumers.incrementAndGet()
                    maximumConcurrentConsumers.updateAndGet { previous -> maxOf(previous, active) }
                    try { delay(CONSUMER_DELAY_MS); consumed.add(chunk) }
                    finally { activeConsumers.decrementAndGet() }
                }
            )
        }

        assertEquals(ITEM_COUNT * CHUNKS_PER_ITEM, consumed.size)
        assertEquals(consumed.size, consumed.toSet().size)
        assertEquals(1, maximumConcurrentConsumers.get())
    }

    @Test
    fun producerFailureCancelsPipelineInsteadOfHanging() = runBlocking {
        val failureMessage = try {
            withTimeout(TEST_TIMEOUT_MS) {
                SmsArchiveParallelBatchPipeline.run(
                    items = (0 until ITEM_COUNT).toList(),
                    producer = { item, emit ->
                        if (item == 0) error(PRODUCER_FAILURE)
                        repeat(CHUNKS_PER_ITEM) { emit(it) }
                    },
                    consume = { delay(CONSUMER_DELAY_MS) }
                )
            }
            null
        } catch (error: IllegalStateException) { error.message }

        assertEquals(PRODUCER_FAILURE, failureMessage)
    }

    @Test
    fun consumerFailureCancelsBlockedProducersAndPropagates() = runBlocking {
        val failureMessage = try {
            withTimeout(TEST_TIMEOUT_MS) {
                SmsArchiveParallelBatchPipeline.run(
                    items = (0 until ITEM_COUNT).toList(),
                    producer = { _, emit -> repeat(CHUNKS_PER_ITEM * 4) { emit(it) } },
                    consume = { error(CONSUMER_FAILURE) }
                )
            }
            null
        } catch (error: IllegalStateException) { error.message }

        assertNotNull("Consumer failure must escape the pipeline", failureMessage)
        assertEquals(CONSUMER_FAILURE, failureMessage)
    }

    private companion object {
        const val ITEM_COUNT = 24
        const val CHUNKS_PER_ITEM = 16
        const val CONSUMER_DELAY_MS = 1L
        const val TEST_TIMEOUT_MS = 5_000L
        const val PRODUCER_FAILURE = "producer failure sentinel"
        const val CONSUMER_FAILURE = "consumer failure sentinel"
    }
}
