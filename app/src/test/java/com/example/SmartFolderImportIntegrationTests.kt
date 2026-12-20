package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.DaleelDatabase
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.ImportWorker
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.SheetColumnMapping
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmartFolderImportIntegrationTests {

    @Test
    fun sameContentCreatesIndependentOwnerSourcesButDeduplicatesForSameOwner() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, DaleelDatabase::class.java)
            .addCallback(DaleelDatabase.SEED_CALLBACK)
            .build()
        try {
            val engine = ImportEngine(database)
            val sheet = ParsedSheetTable(
                name = "contacts",
                headers = listOf("الاسم", "رقم الهاتف"),
                rows = listOf(listOf("محمد صالح", "771234567")),
                hasHeaderRow = true,
                detectedNameColumn = 0,
                detectedPhoneColumns = listOf(1)
            )
            val candidates = engine.extractCandidatesFromSheets(
                listOf(sheet),
                listOf(SheetColumnMapping("contacts", true, true, 0, listOf(1)))
            )

            suspend fun importFor(owner: String) {
                val (_, entries) = engine.buildPreview(
                    fileName = owner,
                    fileUriHash = "uri-$owner",
                    sourceType = ImportSourceType.XLSX,
                    sheetOrTableCount = 1,
                    candidates = candidates,
                    contentHash = "identical-logical-content"
                )
                engine.commitCompactImportTransaction(
                    fileName = owner,
                    fileUriHash = "uri-$owner",
                    contentHash = "identical-logical-content",
                    sourceType = ImportSourceType.XLSX,
                    sheetOrTableCount = 1,
                    preparedEntries = entries
                )
            }

            val folderBatch = listOf(
                ImportWorker.SerializableSpreadsheetSource(
                    order = 1, fileName = "first.xlsx", sourceType = "XLSX",
                    filePath = "/tmp/first.xlsx", ownerName = "محمد صالح", contentHash = "identical-logical-content"
                ),
                ImportWorker.SerializableSpreadsheetSource(
                    order = 2, fileName = "second.xlsx", sourceType = "XLSX",
                    filePath = "/tmp/second.xlsx", ownerName = "أحمد علي", contentHash = "identical-logical-content"
                )
            )
            ImportWorker.selectIncludedSources(folderBatch).forEach { source ->
                importFor(source.ownerName)
            }

            val sourcesAfterBatch = database.importSourceDao().getAllSync()
            assertEquals(2, sourcesAfterBatch.size)
            assertEquals(setOf("محمد صالح", "أحمد علي"), sourcesAfterBatch.map { it.fileName }.toSet())
            assertNotEquals(sourcesAfterBatch[0].id, sourcesAfterBatch[1].id)
            assertTrue(sourcesAfterBatch.all { it.contentHash == "identical-logical-content" })

            val firstSource = sourcesAfterBatch.first { it.fileName == "محمد صالح" }
            importFor("محمد صالح")
            val afterSameOwnerRetry = database.importSourceDao().getAllSync()
            assertEquals(2, afterSameOwnerRetry.size)
            assertEquals(firstSource.id, afterSameOwnerRetry.first { it.fileName == "محمد صالح" }.id)
        } finally {
            database.close()
        }
    }

    @Test
    fun explicitFileAndSheetExclusionsAreNeverReenabledByFallback() {
        val includedFile = ImportWorker.SerializableSpreadsheetSource(
            order = 1, fileName = "one.xlsx", sourceType = "XLSX",
            filePath = "/tmp/one.xlsx", ownerName = "مالك 1", included = true
        )
        val excludedFile = includedFile.copy(
            order = 2, fileName = "two.xlsx", filePath = "/tmp/two.xlsx",
            ownerName = "مالك 2", included = false
        )
        assertEquals(
            listOf(includedFile),
            ImportWorker.selectIncludedSources(listOf(excludedFile, includedFile))
        )

        val firstSheet = ParsedSheetTable(
            name = "1 • one.xlsx • contacts",
            headers = listOf("الاسم", "الهاتف"),
            rows = listOf(listOf("مسموح", "771234567")),
            hasHeaderRow = true, detectedNameColumn = 0, detectedPhoneColumns = listOf(1)
        )
        val secondSheet = firstSheet.copy(
            name = "1 • one.xlsx • archive",
            rows = listOf(listOf("مستبعد", "771234568"))
        )
        val allExcluded = ImportWorker.resolveSourceMappings(
            sheets = listOf(firstSheet, secondSheet),
            mappings = listOf(
                SheetColumnMapping(firstSheet.name, false, true, 0, listOf(1)),
                SheetColumnMapping(secondSheet.name, false, true, 0, listOf(1))
            ),
            mappingsProvided = true,
            sourcePrefix = "1 • one.xlsx •"
        )
        assertTrue(allExcluded.isEmpty())

        val explicitSelection = ImportWorker.resolveSourceMappings(
            sheets = listOf(firstSheet, secondSheet),
            mappings = listOf(
                SheetColumnMapping(firstSheet.name, true, true, 0, listOf(1)),
                SheetColumnMapping(secondSheet.name, false, true, 0, listOf(1))
            ),
            mappingsProvided = true,
            sourcePrefix = "1 • one.xlsx •"
        )
        assertEquals(listOf(firstSheet.name), explicitSelection.map { it.sheetOrTableName })

        val legacyFallback = ImportWorker.resolveSourceMappings(
            sheets = listOf(firstSheet, secondSheet),
            mappings = emptyList(),
            mappingsProvided = false,
            sourcePrefix = "1 • one.xlsx •"
        )
        assertEquals(2, legacyFallback.size)
        assertTrue(legacyFallback.all { it.include })
    }
}
