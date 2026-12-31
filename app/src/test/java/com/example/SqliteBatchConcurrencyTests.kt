package com.example

import com.example.domain.importer.mapWithConcurrencyLimit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SqliteBatchConcurrencyTests {

    @Test
    fun externalDatabasePreparationRunsWithAtMostFourConcurrentWorkers() = runBlocking {
        val activeWorkers = AtomicInteger(0)
        val peakWorkers = AtomicInteger(0)

        val results = (1..12).mapWithConcurrencyLimit(maxConcurrency = 4) { item ->
            val active = activeWorkers.incrementAndGet()
            peakWorkers.updateAndGet { previous -> maxOf(previous, active) }
            try {
                delay(40)
                item * 2
            } finally {
                activeWorkers.decrementAndGet()
            }
        }

        assertEquals((1..12).map { it * 2 }, results)
        assertEquals(4, peakWorkers.get())
        assertTrue(activeWorkers.get() == 0)
    }
}
