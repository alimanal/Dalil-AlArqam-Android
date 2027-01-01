package com.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ExternalSqliteExplorerRepository
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class ExternalSqliteExplorerSqlCipherTests {
    @Test
    fun encryptedExternalDatabaseSchemaAndKeysetPagesRemainReadOnly() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "explorer-encrypted-" + System.nanoTime() + ".db")
        val passphrase = "Daleel-Explorer-Test-Key-2026"
        try {
            CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase,
                null,
                CipherSQLiteDatabase.OPEN_READWRITE or CipherSQLiteDatabase.CREATE_IF_NECESSARY,
                null
            ).use { db ->
                db.execSQL("CREATE TABLE people(person_id INTEGER PRIMARY KEY, display_name TEXT)")
                db.execSQL("CREATE INDEX idx_people_display ON people(display_name)")
                db.execSQL("INSERT INTO people(person_id, display_name) VALUES(1, 'Encrypted Person')")
                db.execSQL("CREATE TABLE phones(phone_id INTEGER PRIMARY KEY, person_id INTEGER, phone TEXT)")
                db.execSQL("CREATE INDEX idx_phones_person ON phones(person_id)")
                db.execSQL("INSERT INTO phones(phone_id, person_id, phone) VALUES(7, 1, '777444444')")
            }
            val before = sha256(file)
            val source = ExternalSqliteSourceEntity(
                displayName = file.name,
                filePath = file.absolutePath,
                contentHash = before,
                fileSizeBytes = file.length(),
                tableName = "people",
                nameColumn = "display_name",
                phoneColumn = "phone",
                encrypted = true
            )
            val schema = ExternalSqliteExplorerRepository.inspect(source, passphrase)
            assertTrue(schema.tables.any { it.name == "phones" })
            assertTrue(schema.relationships.any { it.childTable == "phones" && it.parentTable == "people" })
            val page = ExternalSqliteExplorerRepository.firstPage(source, "people", passphrase)
            assertEquals(1, page.rows.size)
            val detail = ExternalSqliteExplorerRepository.details(source, schema, "people", 1L, passphrase)
            assertEquals(1, detail.related.single { it.table == "phones" }.records.size)
            assertEquals(before, sha256(file))
        } finally {
            file.delete()
        }
    }

    @Test
    fun automaticEightTableLogLayoutSearchAndParentLookupsWorkOnSqlCipher() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "eight-table-sqlcipher-" + System.nanoTime() + ".db")
        val passphrase = "Eight-Table-Relational-Test-Key"
        try {
            CipherSQLiteDatabase.openDatabase(
                file.absolutePath,
                passphrase,
                null,
                CipherSQLiteDatabase.OPEN_READWRITE or CipherSQLiteDatabase.CREATE_IF_NECESSARY,
                null
            ).use { db ->
                db.execSQL("CREATE TABLE companys_numbers(number TEXT, sim_numbers TEXT, imsi_number TEXT, imei_number TEXT, names TEXT, card_number TEXT, card_type TEXT, activation_date TEXT, activation_address TEXT, activation_state TEXT)")
                db.execSQL("CREATE INDEX idx_company_number ON companys_numbers(number)")
                db.execSQL("CREATE INDEX idx_company_sim_number ON companys_numbers(sim_numbers)")
                db.execSQL("CREATE INDEX idx_company_imsi ON companys_numbers(imsi_number)")
                db.execSQL("CREATE INDEX idx_company_imei ON companys_numbers(imei_number)")
                db.execSQL("CREATE INDEX idx_company_names ON companys_numbers(names)")
                db.execSQL("CREATE INDEX idx_company_card ON companys_numbers(card_number)")
                db.execSQL("INSERT INTO companys_numbers VALUES('777900001','777900002','IMSI-001','IMEI-001','Alice','CARD-001','NATIONAL','2026-01-01','Sanaa','ACTIVE')")

                db.execSQL("CREATE TABLE rowdata(id INTEGER PRIMARY KEY, phone_serial TEXT, phone_accounts TEXT, phone_more_data_row TEXT, sim_imei TEXT, created_at TEXT, sim TEXT)")
                db.execSQL("CREATE INDEX idx_rowdata_serial ON rowdata(phone_serial)")
                db.execSQL("CREATE INDEX idx_rowdata_imei ON rowdata(sim_imei)")
                db.execSQL("CREATE INDEX idx_rowdata_sim ON rowdata(sim)")
                db.execSQL("INSERT INTO rowdata VALUES(101,'SERIAL-001','accounts payload','more row data','IMEI-001','2026-01-02','SIM-001')")

                db.execSQL("CREATE TABLE contacts_numbers(id INTEGER PRIMARY KEY, phones TEXT, name TEXT, sim_imei TEXT, phone_serial TEXT, created_at TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts_numbers(phones)")
                db.execSQL("CREATE INDEX idx_contacts_name ON contacts_numbers(name)")
                db.execSQL("CREATE INDEX idx_contacts_imei ON contacts_numbers(sim_imei)")
                db.execSQL("CREATE INDEX idx_contacts_serial ON contacts_numbers(phone_serial)")
                db.execSQL("CREATE INDEX idx_contacts_rowdata ON contacts_numbers(row_data_id)")
                db.execSQL("CREATE INDEX idx_contacts_imsi ON contacts_numbers(imsi)")
                db.execSQL("CREATE INDEX idx_contacts_sim ON contacts_numbers(sim)")
                db.execSQL("INSERT INTO contacts_numbers VALUES(201,'777100001','Alice','IMEI-001','SERIAL-001','2026-01-03',101,'IMSI-001','SIM-001')")

                db.execSQL("CREATE TABLE contacts_nambers2(id INTEGER PRIMARY KEY, phones TEXT, name TEXT, sim_imei TEXT, phone_serial TEXT, created_at TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
                db.execSQL("CREATE INDEX idx_contacts2_phone ON contacts_nambers2(phones)")
                db.execSQL("CREATE INDEX idx_contacts2_name ON contacts_nambers2(name)")
                db.execSQL("CREATE INDEX idx_contacts2_imei ON contacts_nambers2(sim_imei)")
                db.execSQL("CREATE INDEX idx_contacts2_serial ON contacts_nambers2(phone_serial)")
                db.execSQL("CREATE INDEX idx_contacts2_rowdata ON contacts_nambers2(row_data_id)")
                db.execSQL("CREATE INDEX idx_contacts2_imsi ON contacts_nambers2(imsi)")
                db.execSQL("CREATE INDEX idx_contacts2_sim ON contacts_nambers2(sim)")
                db.execSQL("INSERT INTO contacts_nambers2 VALUES(202,'777100002','Bob','IMEI-001','SERIAL-001','2026-01-04',101,'IMSI-001','SIM-001')")

                db.execSQL("CREATE TABLE numbers_logs(id INTEGER PRIMARY KEY, search_field TEXT, sim_imei TEXT, created_at TEXT, phone_serial TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
                db.execSQL("CREATE INDEX idx_numbers_search_field ON numbers_logs(search_field)")
                db.execSQL("CREATE INDEX idx_numbers_rowdata ON numbers_logs(row_data_id)")
                db.execSQL("INSERT INTO numbers_logs VALUES(301,'777100003','IMEI-001','2026-01-05','SERIAL-001',101,'IMSI-001','SIM-001')")

                db.execSQL("CREATE TABLE search_logs(id INTEGER PRIMARY KEY, search_field TEXT, sim_imei TEXT, created_at TEXT, phone_serial TEXT, row_data_id INTEGER, imsi TEXT, sim TEXT)")
                db.execSQL("CREATE INDEX idx_search_logs_search_field ON search_logs(search_field)")
                db.execSQL("CREATE INDEX idx_search_logs_rowdata ON search_logs(row_data_id)")
                db.execSQL("INSERT INTO search_logs VALUES(302,'log query','IMEI-001','2026-01-06','SERIAL-001',101,'IMSI-001','SIM-001')")

                db.execSQL("CREATE TABLE sources(source_code TEXT, source TEXT)")
                db.execSQL("CREATE UNIQUE INDEX idx_sources_code ON sources(source_code)")
                db.execSQL("INSERT INTO sources VALUES('SRC-001','Imported source name')")

                db.execSQL("CREATE TABLE sources_data(id INTEGER PRIMARY KEY, number TEXT, name TEXT, rource_code TEXT, date TEXT, note TEXT)")
                db.execSQL("CREATE INDEX idx_source_data_number ON sources_data(number)")
                db.execSQL("CREATE INDEX idx_source_data_name ON sources_data(name)")
                db.execSQL("CREATE INDEX idx_source_data_rource_code ON sources_data(rource_code)")
                db.execSQL("INSERT INTO sources_data VALUES(401,'777100004','Carol','SRC-001','2026-01-07','linked note')")
            }

            val before = sha256(file)
            val source = ExternalSqliteSourceEntity(
                displayName = file.name,
                filePath = file.absolutePath,
                contentHash = before,
                fileSizeBytes = file.length(),
                tableName = "companys_numbers",
                nameColumn = "names",
                phoneColumn = "number",
                encrypted = true
            )
            val schema = ExternalSqliteExplorerRepository.inspect(source, passphrase)
            assertEquals(8, schema.tables.size)
            assertTrue(schema.relationships.any {
                it.childTable == "contacts_numbers" && it.childColumn == "row_data_id" &&
                    it.parentTable == "rowdata" && it.parentColumn == "id"
            })
            assertTrue(schema.relationships.any {
                it.childTable == "sources_data" && it.childColumn == "rource_code" &&
                    it.parentTable == "sources" && it.parentColumn == "source_code"
            })

            suspend fun search(mode: ExternalSqliteExplorerRepository.SearchMode, term: String) =
                ExternalSqliteExplorerRepository.searchIndexed(source, schema, term, passphrase, mode = mode)

            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.PHONE, "777100001")
                .any { it.table == "contacts_numbers" && it.column == "phones" })
            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.PHONE, "777100004")
                .any { it.table == "sources_data" && it.column == "number" })
            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.NAME, "Alice")
                .any { it.table == "contacts_numbers" && it.column == "name" })
            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMEI_SERIAL, "IMEI-001")
                .any { it.table == "rowdata" && it.column == "sim_imei" })
            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMSI_SIM, "IMSI-001")
                .any { it.table == "contacts_numbers" && it.column == "imsi" })
            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.IMSI_SIM, "SIM-001")
                .any { it.table == "rowdata" && it.column == "sim" })
            assertTrue(search(ExternalSqliteExplorerRepository.SearchMode.CARD_NUMBER, "CARD-001")
                .any { it.table == "companys_numbers" && it.column == "card_number" })

            val contactDetails = ExternalSqliteExplorerRepository.details(
                source, schema, "contacts_numbers", 201L, passphrase
            )
            val rowData = contactDetails.related.flatMap { it.records }
                .first { it.table == "rowdata" && it.rowId == 101L }
            assertEquals("accounts payload", rowData.fields.toMap()["phone_accounts"])
            assertEquals("more row data", rowData.fields.toMap()["phone_more_data_row"])
            assertEquals("SERIAL-001", rowData.fields.toMap()["phone_serial"])

            val sourceDetails = ExternalSqliteExplorerRepository.details(
                source, schema, "sources_data", 401L, passphrase
            )
            val linkedSource = sourceDetails.related.flatMap { it.records }.first { it.table == "sources" }
            assertEquals("Imported source name", linkedSource.fields.toMap()["source"])
            assertEquals(before, sha256(file))
        } finally {
            file.delete()
        }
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
