package com.example

import com.example.domain.importer.ExternalSqliteSourceRepository
import com.example.domain.normalization.PhoneNormalizer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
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


    @Test
    fun nameSidecarBuildIsLazyUntilNameSearchRequestsIt() {
        assertEquals(
            false,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = false,
                hasStructuralSidecar = false,
                state = "PENDING"
            )
        )
        assertEquals(
            true,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = false,
                hasStructuralSidecar = false,
                state = "REQUESTED"
            )
        )
        assertEquals(
            true,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = false,
                hasStructuralSidecar = true,
                state = "PENDING"
            )
        )
        assertEquals(
            false,
            ExternalSqliteSourceRepository.shouldBuildNameAuxiliaryIndex(
                hasReadySidecar = true,
                hasStructuralSidecar = true,
                state = "BUILDING"
            )
        )
    }

    @Test
    fun dictionaryLookupRequiresSingleColumnUniqueTokenIndex() {
        android.database.sqlite.SQLiteDatabase.create(null).use { db ->
            db.execSQL("CREATE TABLE name_token_dictionary(token TEXT NOT NULL UNIQUE)")
            assertEquals(true, ExternalSqliteSourceRepository.hasUniqueTokenDictionaryIndex(db))

            db.execSQL("DROP TABLE name_token_dictionary")
            db.execSQL("CREATE TABLE name_token_dictionary(token TEXT NOT NULL)")
            db.execSQL("CREATE INDEX idx_dictionary_token ON name_token_dictionary(token)")
            assertEquals(false, ExternalSqliteSourceRepository.hasUniqueTokenDictionaryIndex(db))

            db.execSQL("DROP INDEX idx_dictionary_token")
            db.execSQL("ALTER TABLE name_token_dictionary ADD COLUMN locale TEXT NOT NULL DEFAULT 'ar'")
            db.execSQL("CREATE UNIQUE INDEX idx_dictionary_composite ON name_token_dictionary(token, locale)")
            assertEquals(false, ExternalSqliteSourceRepository.hasUniqueTokenDictionaryIndex(db))
        }
    }
}
