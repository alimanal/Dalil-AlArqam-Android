package com.example

import com.example.domain.importer.ExternalSqliteSourceRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalSqliteSourceRepositoryTests {

    @Test
    fun missingSidecarAlwaysResetsSavedCheckpoint() {
        assertEquals(
            null,
            ExternalSqliteSourceRepository.checkpointForExistingIndex(
                sidecarExists = false,
                savedCheckpoint = 9_000_000L
            )
        )
    }

    @Test
    fun existingSidecarPreservesCommittedCheckpoint() {
        assertEquals(
            9_000_000L,
            ExternalSqliteSourceRepository.checkpointForExistingIndex(
                sidecarExists = true,
                savedCheckpoint = 9_000_000L
            )
        )
    }

    @Test
    fun newSidecarStartsWithoutCheckpoint() {
        assertEquals(
            null,
            ExternalSqliteSourceRepository.checkpointForExistingIndex(
                sidecarExists = true,
                savedCheckpoint = null
            )
        )
    }
}
