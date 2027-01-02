package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ExternalSqliteExplorerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalSqliteExplorerRepositoryTests {
    @Test
    fun discoversTablesIndexesAndForeignKeysAndLoadsRelatedRecordsReadOnly() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "external-explorer-test").apply { mkdirs() }
        val sourceFile = File(directory, "relational.db")
        sourceFile.delete()
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
            db.execSQL("PRAGMA foreign_keys=ON")
            db.execSQL("CREATE TABLE people(person_id INTEGER PRIMARY KEY, display_name TEXT NOT NULL)")
            db.execSQL("CREATE INDEX idx_people_display_name ON people(display_name)")
            db.execSQL(
                "CREATE TABLE phone_records(phone_id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL, phone TEXT NOT NULL, " +
                    "FOREIGN KEY(person_id) REFERENCES people(person_id))"
            )
            db.execSQL("CREATE INDEX idx_phone_records_person ON phone_records(person_id)")
            db.execSQL("INSERT INTO people(person_id, display_name) VALUES(1, 'Ali')")
            db.execSQL("INSERT INTO people(person_id, display_name) VALUES(2, 'Ahmed')")
            db.execSQL("INSERT INTO phone_records(phone_id, person_id, phone) VALUES(10, 1, '777111111')")
            db.execSQL("INSERT INTO phone_records(phone_id, person_id, phone) VALUES(11, 1, '777222222')")
            db.execSQL("INSERT INTO phone_records(phone_id, person_id, phone) VALUES(12, 2, '777333333')")
            db.execSQL("CREATE TABLE events(event_id INTEGER PRIMARY KEY, event_value TEXT NOT NULL)")
            db.beginTransaction()
            try {
                val insert = db.compileStatement("INSERT INTO events(event_value) VALUES(?)")
                try {
                    for (index in 1..250) {
                        insert.clearBindings()
                        insert.bindString(1, "event-$index")
                        insert.executeInsert()
                    }
                } finally {
                    insert.close()
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        val sourceHashBefore = sha256(sourceFile)
        val source = ExternalSqliteSourceEntity(
            displayName = sourceFile.name,
            filePath = sourceFile.absolutePath,
            contentHash = sourceHashBefore,
            fileSizeBytes = sourceFile.length(),
            tableName = "people",
            nameColumn = "display_name",
            phoneColumn = "phone"
        )

        val schema = ExternalSqliteExplorerRepository.inspect(source)
        assertTrue(schema.tables.map { it.name }.containsAll(listOf("people", "phone_records", "events")))
        val people = schema.tables.single { it.name == "people" }
        assertTrue(people.indexedColumns.contains("display_name"))
        assertNotNull(people.estimatedRows)
        assertTrue(schema.relationships.any {
            it.childTable == "phone_records" && it.childColumn == "person_id" &&
                it.parentTable == "people" && it.parentColumn == "person_id" && !it.inferred
        })

        val hits = ExternalSqliteExplorerRepository.searchIndexed(source, schema, "Ali")
        assertEquals(1, hits.size)
        assertEquals("people", hits.single().table)
        assertEquals("display_name", hits.single().column)

        val details = ExternalSqliteExplorerRepository.details(source, schema, "people", 1L)
        assertEquals("Ali", details.record.fields.toMap()["display_name"])
        val phones = details.related.single { it.table == "phone_records" }
        assertEquals(2, phones.records.size)
        assertTrue(phones.records.all { it.fields.toMap()["person_id"] == "1" })

        val first = ExternalSqliteExplorerRepository.firstPage(source, "events")
        assertEquals(100, first.rows.size)
        assertEquals(100L, first.nextRowId)
        assertTrue(first.hasMore)
        val second = ExternalSqliteExplorerRepository.nextPage(source, "events", first.nextRowId!!)
        assertEquals(100, second.rows.size)
        assertEquals(101L, second.rows.first().rowId)
        assertEquals(200L, second.nextRowId)
        val third = ExternalSqliteExplorerRepository.nextPage(source, "events", second.nextRowId!!)
        assertEquals(50, third.rows.size)
        assertFalse(third.hasMore)

        assertEquals(sourceHashBefore, sha256(sourceFile))
    }

    @Test
    fun detectsEightTableLogDatabaseSearchesEverySpecializedIndexAndFollowsKnownRelations() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "eight-table-log-layout").apply { mkdirs() }
        val sourceFile = File(directory, "logsdb-eight-tables.db")
        sourceFile.delete()
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
            db.execSQL("CREATE TABLE companys_numbers(number TEXT PRIMARY KEY, sim_numbers TEXT, imsi_number TEXT, imei_number TEXT, names TEXT, card_number TEXT, card_type TEXT, activation_date TEXT, activation_address TEXT, activation_state TEXT)")
            db.execSQL("CREATE INDEX idx_company_number ON companys_numbers(number)")
            db.execSQL("CREATE INDEX idx_company_sim_numbers ON companys_numbers(sim_numbers)")
            db.execSQL("CREATE INDEX idx_company_imsi ON companys_numbers(imsi_number)")
            db.execSQL("CREATE INDEX idx_company_imei ON companys_numbers(imei_number)")
            db.execSQL("CREATE INDEX idx_company_names ON companys_numbers(names)")
            db.execSQL("CREATE INDEX idx_company_card ON companys_numbers(card_number)")
            db.execSQL("INSERT INTO companys_numbers VALUES('777900001','777900002','IMSI-001','IMEI-001','أليس','CARD-001','NATIONAL','2026-01-01','صنعاء','ACTIVE')")

            db.execSQL("CREATE TABLE rowdata(id INTEGER PRIMARY KEY, phone_serial TEXT, phone_accounts TEXT, phone_more_data_row TEXT, sim_imei TEXT, created_at TEXT, sim TEXT)")
            db.execSQL("CREATE INDEX idx_rowdata_serial ON rowdata(phone_serial)")
            db.execSQL("CREATE INDEX idx_rowdata_sim_imei ON rowdata(sim_imei)")
            db.execSQL("CREATE INDEX idx_rowdata_sim ON rowdata(sim)")
            db.execSQL("CREATE INDEX idx_rowdata_accounts ON rowdata(phone_accounts)")
            db.execSQL("CREATE INDEX idx_rowdata_more_data ON rowdata(phone_more_data_row)")
            db.execSQL("INSERT INTO rowdata VALUES(101,'SERIAL-001','777100006 accounts payload','777100007 more row data','IMEI-001','2026-01-02','SIM-001')")

            db.execSQL("CREATE TABLE contacts_nambers(id INTEGER PRIMARY KEY, phones TEXT, name TEXT, sim_imei TEXT, phone_serial TEXT, created_at TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
            db.execSQL("CREATE INDEX index_contacts_nambers_phones ON contacts_nambers(phones)")
            db.execSQL("CREATE INDEX index_contacts_nambers_name ON contacts_nambers(name)")
            db.execSQL("CREATE INDEX idx_contacts_sim_imei ON contacts_nambers(sim_imei)")
            db.execSQL("CREATE INDEX index_contacts_nambers_phone_serial ON contacts_nambers(phone_serial)")
            db.execSQL("CREATE INDEX idx_contacts_row_data ON contacts_nambers(row_data_id)")
            db.execSQL("CREATE INDEX idx_contacts_imsi ON contacts_nambers(imsi)")
            db.execSQL("CREATE INDEX idx_contacts_sim ON contacts_nambers(sim)")
            db.execSQL("INSERT INTO contacts_nambers VALUES(201,'777100001','Alice','IMEI-001','SERIAL-001','2026-01-03',101,'IMSI-001','SIM-001')")

            db.execSQL("CREATE TABLE contacts_nambers2(id INTEGER PRIMARY KEY, phones TEXT, name TEXT, sim_imei TEXT, phone_serial TEXT, created_at TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
            db.execSQL("CREATE INDEX idx_contacts2_phone ON contacts_nambers2(phones)")
            db.execSQL("CREATE INDEX idx_contacts2_name ON contacts_nambers2(name)")
            db.execSQL("CREATE INDEX idx_contacts2_sim_imei ON contacts_nambers2(sim_imei)")
            db.execSQL("CREATE INDEX idx_contacts2_serial ON contacts_nambers2(phone_serial)")
            db.execSQL("CREATE INDEX idx_contacts2_row_data ON contacts_nambers2(row_data_id)")
            db.execSQL("CREATE INDEX idx_contacts2_imsi ON contacts_nambers2(imsi)")
            db.execSQL("CREATE INDEX idx_contacts2_sim ON contacts_nambers2(sim)")
            db.execSQL("INSERT INTO contacts_nambers2 VALUES(202,'777100002','Bob','IMEI-001','SERIAL-001','2026-01-04',101,'IMSI-001','SIM-001')")

            db.execSQL("CREATE TABLE nambers_logs(id INTEGER PRIMARY KEY, search_field TEXT, sim_imei TEXT, created_at TEXT, phone_serial TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
            db.execSQL("CREATE INDEX idx_numbers_log_phone ON nambers_logs(search_field)")
            db.execSQL("CREATE INDEX idx_numbers_log_imei ON nambers_logs(sim_imei)")
            db.execSQL("CREATE INDEX idx_numbers_log_serial ON nambers_logs(phone_serial)")
            db.execSQL("CREATE INDEX idx_numbers_log_row_data ON nambers_logs(row_data_id)")
            db.execSQL("CREATE INDEX idx_numbers_log_imsi ON nambers_logs(imsi)")
            db.execSQL("CREATE INDEX idx_numbers_log_sim ON nambers_logs(sim)")
            db.execSQL("INSERT INTO nambers_logs VALUES(301,'777100003','IMEI-001','2026-01-05','SERIAL-001',101,'IMSI-001','SIM-001')")

            db.execSQL("CREATE TABLE search_logs(id INTEGER PRIMARY KEY, search_field TEXT, sim_imei TEXT, created_at TEXT, phone_serial TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
            db.execSQL("CREATE INDEX idx_search_log_phone ON search_logs(search_field)")
            db.execSQL("CREATE INDEX idx_search_log_imei ON search_logs(sim_imei)")
            db.execSQL("CREATE INDEX idx_search_log_serial ON search_logs(phone_serial)")
            db.execSQL("CREATE INDEX idx_search_log_row_data ON search_logs(row_data_id)")
            db.execSQL("CREATE INDEX idx_search_log_imsi ON search_logs(imsi)")
            db.execSQL("CREATE INDEX idx_search_log_sim ON search_logs(sim)")
            db.execSQL("INSERT INTO search_logs VALUES(302,'777100005','IMEI-001','2026-01-06','SERIAL-001',101,'IMSI-001','SIM-001')")

            db.execSQL("CREATE TABLE sources(source_code TEXT PRIMARY KEY, source TEXT)")
            db.execSQL("CREATE UNIQUE INDEX idx_sources_code ON sources(source_code)")
            db.execSQL("INSERT INTO sources VALUES('SRC-001','Imported operator database')")

            db.execSQL("CREATE TABLE sources_data(id INTEGER PRIMARY KEY, number TEXT, name TEXT, rource_code TEXT, date TEXT, note TEXT)")
            db.execSQL("CREATE INDEX idx_sources_data_number ON sources_data(number)")
            db.execSQL("CREATE INDEX idx_sources_data_name ON sources_data(name)")
            db.execSQL("CREATE INDEX idx_sources_data_rource_code ON sources_data(rource_code)")
            db.execSQL("INSERT INTO sources_data VALUES(401,'777100004','Carol','SRC-001','2026-01-07','Source-linked note')")
            db.execSQL("CREATE TABLE IF NOT EXISTS android_metadata(locale TEXT)")
            db.execSQL("CREATE TABLE room_master_table(id INTEGER PRIMARY KEY, identity_hash TEXT)")
        }

        val before = sha256(sourceFile)
        val source = ExternalSqliteSourceEntity(
            displayName = sourceFile.name,
            filePath = sourceFile.absolutePath,
            contentHash = before,
            fileSizeBytes = sourceFile.length(),
            tableName = "companys_numbers",
            nameColumn = "names",
            phoneColumn = "number"
        )
        val schema = ExternalSqliteExplorerRepository.inspect(source)
        assertEquals(8, schema.tables.size)
        assertTrue(schema.tables.none { it.name.equals("android_metadata", ignoreCase = true) })
        assertTrue(schema.tables.none { it.name.equals("room_master_table", ignoreCase = true) })
        assertEquals(
            setOf("companys_numbers", "contacts_nambers", "contacts_nambers2", "nambers_logs", "search_logs", "rowdata", "sources", "sources_data"),
            schema.tables.map { it.name }.toSet()
        )
        assertTrue(schema.relationships.any {
            it.childTable == "contacts_nambers" && it.childColumn == "row_data_id" &&
                it.parentTable == "rowdata" && it.parentColumn == "id"
        })
        assertTrue(schema.relationships.any {
            it.childTable == "contacts_nambers2" && it.childColumn == "row_data_id" &&
                it.parentTable == "rowdata" && it.parentColumn == "id"
        })
        assertTrue(schema.relationships.any {
            it.childTable == "nambers_logs" && it.childColumn == "row_data_id" &&
                it.parentTable == "rowdata" && it.parentColumn == "id"
        })
        assertTrue(schema.relationships.any {
            it.childTable == "search_logs" && it.childColumn == "row_data_id" &&
                it.parentTable == "rowdata" && it.parentColumn == "id"
        })
        assertTrue(schema.relationships.any {
            it.childTable == "sources_data" && it.childColumn == "rource_code" &&
                it.parentTable == "sources" && it.parentColumn == "source_code"
        })

        suspend fun search(mode: ExternalSqliteExplorerRepository.SearchMode, term: String) =
            ExternalSqliteExplorerRepository.searchIndexed(source, schema, term, mode = mode)

        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.PHONE, "777100001")
            .any { it.table == "contacts_nambers" && it.column == "phones" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.PHONE, "777100004")
            .any { it.table == "sources_data" && it.column == "number" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.PHONE, "777100003")
            .any { it.table == "nambers_logs" && it.column == "search_field" })
        assertFalse(search(ExternalSqliteExplorerRepository.SearchMode.PHONE, "777100005")
            .any { it.table == "search_logs" && it.column == "search_field" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.SEARCH_TEXT, "777100005")
            .any { it.table == "search_logs" && it.column == "search_field" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.NAME, "777100006")
            .any { it.table == "rowdata" && it.column == "phone_accounts" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.DEVICE_DATA, "777100007")
            .any { it.table == "rowdata" && it.column == "phone_more_data_row" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.NAME, "Alice")
            .any { it.table == "contacts_nambers" && it.column == "name" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMEI_SERIAL, "IMEI-001")
            .any { it.table == "rowdata" && it.column == "sim_imei" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMEI_SERIAL, "SERIAL-001")
            .any { it.table == "contacts_nambers" && it.column == "phone_serial" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMSI_SIM, "IMSI-001")
            .any { it.table == "contacts_nambers" && it.column == "imsi" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMSI_SIM, "SIM-001")
            .any { it.table == "rowdata" && it.column == "sim" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.CARD_NUMBER, "CARD-001")
            .any { it.table == "companys_numbers" && it.column == "card_number" })
        assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.ALL, "SRC-001")
            .any { it.table == "sources_data" && it.column == "rource_code" })

        val contactDetails = ExternalSqliteExplorerRepository.details(source, schema, "contacts_nambers", 201L)
        val parent = contactDetails.related.flatMap { it.records }
            .first { it.table == "rowdata" && it.rowId == 101L }
        val parentFields = parent.fields.toMap()
        assertEquals("777100006 accounts payload", parentFields["phone_accounts"])
        assertEquals("777100007 more row data", parentFields["phone_more_data_row"])
        assertEquals("SERIAL-001", parentFields["phone_serial"])

        val sourceDetails = ExternalSqliteExplorerRepository.details(source, schema, "sources_data", 401L)
        val sourceRecord = sourceDetails.related.flatMap { it.records }
            .first { it.table == "sources" }
        assertEquals("Imported operator database", sourceRecord.fields.toMap()["source"])
        assertEquals("Source-linked note", sourceDetails.record.fields.toMap()["note"])
        assertEquals("2026-01-07", sourceDetails.record.fields.toMap()["date"])

        val nativePlans = listOf(
            Triple("companys_numbers", "number", true),
            Triple("contacts_nambers", "phones", false),
            Triple("contacts_nambers", "name", false),
            Triple("contacts_nambers", "phone_serial", false),
            Triple("sources", "source_code", true)
        )
        nativePlans.forEach { (table, column, exact) ->
            val plan = ExternalSqliteExplorerRepository.explainIndexedLookup(
                source, schema, table, column, "777100001", exactOnly = exact
            )
            assertTrue("$table.$column must use an original index: $plan",
                plan.any { it.contains("SEARCH", true) && it.contains("INDEX", true) })
            assertTrue("$table.$column must not scan its table: $plan",
                plan.none { it.contains("SCAN", true) })
        }
        val rowDataPrimaryKeyPlan = ExternalSqliteExplorerRepository.explainIndexedLookup(
            source, schema, "rowdata", "id", "101", exactOnly = true
        )
        assertTrue("rowdata.id must use the native INTEGER PRIMARY KEY: $rowDataPrimaryKeyPlan",
            rowDataPrimaryKeyPlan.any { it.contains("SEARCH", true) })
        assertTrue(rowDataPrimaryKeyPlan.none { it.contains("SCAN", true) })

        val contactResult = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source = source,
            schema = schema,
            queries = listOf("777100001"),
            limit = 12,
            detailLimit = 4,
            maxRelatedRecords = 120,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_PHONE,
            exactOnly = true
        ).first { it.hit.table == "contacts_nambers" }
        val contactRecords = listOf(contactResult.details.record) +
            contactResult.details.related.flatMap { it.records }
        val contactFields = contactResult.details.record.fields.toMap()
        assertEquals("Alice", contactFields["name"])
        assertEquals("IMEI-001", contactFields["sim_imei"])
        assertEquals("SERIAL-001", contactFields["phone_serial"])
        assertEquals("2026-01-03", contactFields["created_at"])
        assertTrue(contactRecords.any { it.table == "rowdata" &&
            it.fields.toMap()["phone_accounts"] == "777100006 accounts payload" })
        assertTrue(contactRecords.any { it.table == "rowdata" &&
            it.fields.toMap()["phone_more_data_row"] == "777100007 more row data" })
        assertTrue(contactRecords.any { it.table == "contacts_nambers2" &&
            it.fields.toMap()["name"] == "Bob" })
        assertTrue(contactRecords.any { it.table == "nambers_logs" &&
            it.fields.toMap()["search_field"] == "777100003" })
        assertTrue(contactRecords.any { it.table == "search_logs" &&
            it.fields.toMap()["search_field"] == "777100005" })

        val companyResult = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source, schema, listOf("777900001"), limit = 8, detailLimit = 3,
            maxRelatedRecords = 40,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_PHONE,
            exactOnly = true
        ).first { it.hit.table == "companys_numbers" }
        val companyFields = companyResult.details.record.fields.toMap()
        assertEquals("777900002", companyFields["sim_numbers"])
        assertEquals("IMSI-001", companyFields["imsi_number"])
        assertEquals("IMEI-001", companyFields["imei_number"])
        assertEquals("CARD-001", companyFields["card_number"])
        assertEquals("NATIONAL", companyFields["card_type"])
        assertEquals("صنعاء", companyFields["activation_address"])

        val sourceResult = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source, schema, listOf("777100004"), limit = 8, detailLimit = 3,
            maxRelatedRecords = 40,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_PHONE,
            exactOnly = true
        ).first { it.hit.table == "sources_data" }
        val sourceRecords = listOf(sourceResult.details.record) + sourceResult.details.related.flatMap { it.records }
        assertEquals("Carol", sourceResult.details.record.fields.toMap()["name"])
        assertEquals("Source-linked note", sourceResult.details.record.fields.toMap()["note"])
        assertTrue(sourceRecords.any { it.table == "sources" &&
            it.fields.toMap()["source"] == "Imported operator database" })

        val nameResult = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source, schema, listOf("Alice"), limit = 8, detailLimit = 3,
            maxRelatedRecords = 40,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_NAME
        ).first { it.hit.table == "contacts_nambers" }
        assertEquals("Alice", nameResult.details.record.fields.toMap()["name"])

        val identifierResults = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source = source,
            schema = schema,
            queries = listOf("IMEI-001"),
            limit = 24,
            detailLimit = 12,
            maxRelatedRecords = 40,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_NAME,
            additionalModes = linkedSetOf(
                ExternalSqliteExplorerRepository.SearchMode.IMEI_SERIAL,
                ExternalSqliteExplorerRepository.SearchMode.IMSI_SIM,
                ExternalSqliteExplorerRepository.SearchMode.CARD_NUMBER,
                ExternalSqliteExplorerRepository.SearchMode.SEARCH_TEXT,
                ExternalSqliteExplorerRepository.SearchMode.DEVICE_DATA
            )
        )
        assertTrue(identifierResults.any {
            it.hit.table == "companys_numbers" && it.hit.column == "imei_number"
        })
        assertTrue(identifierResults.any {
            it.hit.table == "rowdata" && it.hit.column == "sim_imei"
        })

        val accountPhoneResults = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source = source,
            schema = schema,
            queries = listOf("777100006"),
            limit = 12,
            detailLimit = 4,
            maxRelatedRecords = 20,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_PHONE
        )
        assertTrue(accountPhoneResults.any {
            it.hit.table == "rowdata" && it.hit.column == "phone_accounts"
        })

        val cardIdentifierResults = ExternalSqliteExplorerRepository.searchIndexedDetailsBatch(
            source = source,
            schema = schema,
            queries = listOf("CARD-001"),
            limit = 12,
            detailLimit = 4,
            maxRelatedRecords = 20,
            mode = ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_NAME,
            additionalModes = setOf(ExternalSqliteExplorerRepository.SearchMode.CARD_NUMBER)
        )
        assertTrue(cardIdentifierResults.any {
            it.hit.table == "companys_numbers" && it.hit.column == "card_number"
        })

        assertEquals(before, sha256(sourceFile))
    }

    @Test
    fun partialIndexesAreNotAdvertisedAsGeneralSearchIndexes() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.cacheDir, "partial-index-explorer-test").apply { mkdirs() }
        val sourceFile = File(directory, "partial-index.db")
        sourceFile.delete()
        SQLiteDatabase.openOrCreateDatabase(sourceFile, null).use { db ->
            db.execSQL("CREATE TABLE partial_records(id INTEGER PRIMARY KEY, value TEXT, enabled INTEGER)")
            db.execSQL("CREATE INDEX idx_partial_value ON partial_records(value) WHERE enabled = 1")
            db.execSQL("INSERT INTO partial_records(id, value, enabled) VALUES(1, 'needle', 0)")
            db.execSQL("CREATE TABLE full_records(id INTEGER PRIMARY KEY, value TEXT)")
            db.execSQL("CREATE INDEX idx_full_value ON full_records(value)")
            db.execSQL("INSERT INTO full_records(id, value) VALUES(2, 'needle')")
        }
        val source = ExternalSqliteSourceEntity(
            displayName = sourceFile.name,
            filePath = sourceFile.absolutePath,
            contentHash = sha256(sourceFile),
            fileSizeBytes = sourceFile.length(),
            tableName = "full_records",
            nameColumn = "value",
            phoneColumn = "value"
        )
        val schema = ExternalSqliteExplorerRepository.inspect(source)
        val partial = schema.tables.single { it.name == "partial_records" }
        val full = schema.tables.single { it.name == "full_records" }

        assertFalse(partial.indexedColumns.contains("value"))
        assertTrue(full.indexedColumns.contains("value"))
        assertTrue(
            ExternalSqliteExplorerRepository.unindexedSearchColumns(
                schema,
                setOf(ExternalSqliteExplorerRepository.SearchMode.ALL)
            ).contains("partial_records.value")
        )
        assertFalse(
            ExternalSqliteExplorerRepository.searchIndexed(
                source,
                schema,
                "needle",
                mode = ExternalSqliteExplorerRepository.SearchMode.ALL
            ).any { it.table == "partial_records" && it.column == "value" }
        )
        assertTrue(
            ExternalSqliteExplorerRepository.searchIndexed(
                source,
                schema,
                "needle",
                mode = ExternalSqliteExplorerRepository.SearchMode.ALL
            ).any { it.table == "full_records" && it.column == "value" }
        )
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
