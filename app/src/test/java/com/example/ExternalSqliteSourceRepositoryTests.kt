package com.example

import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.normalization.PhoneNormalizer
import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalSqliteSourceRepositoryTests {


    @Test
    fun externalLookupKeysIncludeDigitsOnlyFormForFormattedArabicPhone() {
        val normalized = PhoneNormalizer.normalize("٧٧١٢٣٤٥٦٧", "YE")
        val keys = PhoneNormalizer.externalLookupKeys("+967 77-123-4567", normalized)
        assertEquals(true, keys.contains("967771234567"))
        assertEquals(true, keys.contains("771234567"))
    }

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
