package com.example

import com.example.domain.importer.ExternalSqliteSourceRepository
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.assertEquals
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


    @Test
    fun nameSearchDoesNotRequireAnIndexOnProjectedPhoneColumn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-name-search-unindexed-phone.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_name_only ON contacts(name)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES('أحمد علي', '777123')")
            }
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "مصدر اختبار",
                        filePath = sourceFile.absolutePath,
                        contentHash = "name-search-unindexed-phone",
                        fileSizeBytes = sourceFile.length(),
                        tableName = "contacts",
                        nameColumn = "name",
                        phoneColumn = "phone",
                        phoneColumnsJson = """["phone"]"""
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-name-search-files").apply { mkdirs() }
                )
                val results = repository.searchEnabledName("أحمد")
                assertEquals(1, results.size)
                assertEquals("أحمد علي", results.single().name)
                assertEquals("777123", results.single().phone)
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }

    @Test
    fun exactPhoneLookupChecksEverySelectedPhoneColumn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "external-multi-phone-columns.db")
        sourceFile.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone_a TEXT, phone_b TEXT)")
                db.execSQL("CREATE INDEX idx_contacts_phone_a ON contacts(phone_a)")
                db.execSQL("CREATE INDEX idx_contacts_phone_b ON contacts(phone_b)")
                db.execSQL("INSERT INTO contacts(name, phone_a, phone_b) VALUES('محمد', '777123', '700456')")
            }
            val room = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                room.externalSqliteSourceDao().insert(
                    ExternalSqliteSourceEntity(
                        displayName = "مصدر أعمدة متعددة",
                        filePath = sourceFile.absolutePath,
                        contentHash = "multi-phone-columns",
                        fileSizeBytes = sourceFile.length(),
                        tableName = "contacts",
                        nameColumn = "name",
                        phoneColumn = "phone_a",
                        phoneColumnsJson = """["phone_a","phone_b"]"""
                    )
                )
                val repository = ExternalSqliteSourceRepository(
                    context.contentResolver,
                    room,
                    context,
                    File(context.cacheDir, "external-multi-phone-files").apply { mkdirs() }
                )
                val results = repository.lookupEnabledExactPhone(listOf("700456"))
                assertEquals(1, results.size)
                assertEquals("محمد", results.single().name)
                assertEquals(1L, results.single().occurrences)
            } finally {
                room.close()
            }
        } finally {
            sourceFile.delete()
        }
    }
}
