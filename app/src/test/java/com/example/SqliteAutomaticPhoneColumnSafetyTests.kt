package com.example

import android.database.sqlite.SQLiteDatabase
import com.example.domain.importer.SqliteColumnInfo
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.SqliteForeignKeyInfo
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteTableInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteAutomaticPhoneColumnSafetyTests {
    @Test
    fun automaticDetectionSelectsPhonesAndNeverSelectsIdOrForeignId() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "sqlite-phone-column-safety.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL(
                    "CREATE TABLE contacts(id INTEGER PRIMARY KEY, owner_id INTEGER, phones TEXT, name TEXT)"
                )
                db.execSQL(
                    "INSERT INTO contacts(id, owner_id, phones, name) VALUES(1, 777111111, '777222222', 'Alice')"
                )
            }

            val inspected = SqliteDbImporter.inspectDatabase(file)
            val contacts = inspected.single { it.name == "contacts" }
            assertEquals(listOf("phones"), contacts.suggestedPhoneCols)

            val suggested = requireNotNull(SqliteDbImporter.autoSuggestMapping(inspected))
            assertEquals(listOf("phones"), suggested.phoneColumns)
            assertFalse(suggested.phoneColumns.any(SqliteDbImporter::isForbiddenPhoneColumnName))
        } finally {
            file.delete()
        }
    }

    @Test
    fun namedNumberPrimaryKeyRemainsAValidPhoneColumn() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val file = File(context.cacheDir, "sqlite-number-primary-key-phone.db")
        file.delete()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                db.execSQL(
                    "CREATE TABLE companys_numbers(number TEXT PRIMARY KEY, names TEXT, sim_numbers TEXT)"
                )
                db.execSQL(
                    "INSERT INTO companys_numbers(number, names, sim_numbers) " +
                        "VALUES('777900001', 'Alice', '777900002')"
                )
            }

            val tables = SqliteDbImporter.inspectDatabase(file)
            val companyTable = tables.single { it.name == "companys_numbers" }
            assertEquals(1, companyTable.columns.single { it.name == "number" }.primaryKeyPosition)
            assertTrue(companyTable.suggestedPhoneCols.contains("number"))
            assertTrue(companyTable.suggestedPhoneCols.contains("sim_numbers"))
            val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables))
            assertEquals(listOf("number", "sim_numbers"), mapping.phoneColumns)
            assertFalse(mapping.phoneColumns.any(SqliteDbImporter::isForbiddenPhoneColumnName))
        } finally {
            file.delete()
        }
    }

    @Test
    fun autoSuggestAndValidatedQueryRejectManuallySuppliedIdentifierPhoneColumns() {
        val table = SqliteTableInfo(
            name = "contacts",
            columns = listOf(
                SqliteColumnInfo("id", "INTEGER", true, 1),
                SqliteColumnInfo("owner_id", "INTEGER", false, 0),
                SqliteColumnInfo("phones", "TEXT", false, 0),
                SqliteColumnInfo("name", "TEXT", false, 0)
            ),
            foreignKeys = listOf(SqliteForeignKeyInfo("owner_id", "owners", "id")),
            rowCount = -1,
            sampleRows = emptyList(),
            suggestedNameCol = "name",
            suggestedPhoneCols = listOf("id", "owner_id", "phones")
        )

        val suggested = requireNotNull(SqliteDbImporter.autoSuggestMapping(listOf(table)))
        assertEquals(listOf("phones"), suggested.phoneColumns)

        val unsafe = SqliteMappingConfig(
            joinMode = SqliteJoinMode.SINGLE_TABLE,
            namesTable = "contacts",
            nameColumn = "name",
            phonesTable = "contacts",
            phoneColumns = listOf("id")
        )
        val file = File(org.robolectric.RuntimeEnvironment.getApplication().cacheDir, "sqlite-manual-id-guard.db")
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("CREATE TABLE contacts(id INTEGER PRIMARY KEY, phones TEXT, name TEXT)")
            db.execSQL("INSERT INTO contacts VALUES(1, '777111111', 'Alice')")
        }
        try {
            SqliteDbImporter.countSourceRows(file, listOf(table), unsafe)
            throw AssertionError("A primary id column was accepted as a phone column.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("id"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun forbiddenIdentifierColumnRuleIsCaseInsensitiveAndDoesNotRejectNumberPrimaryKey() {
        assertTrue(SqliteDbImporter.isForbiddenPhoneColumnName("id"))
        assertTrue(SqliteDbImporter.isForbiddenPhoneColumnName("ID"))
        assertTrue(SqliteDbImporter.isForbiddenPhoneColumnName("owner_id"))
        assertTrue(SqliteDbImporter.isForbiddenPhoneColumnName("ROW_DATA_ID"))
        assertFalse(SqliteDbImporter.isForbiddenPhoneColumnName("number"))
    }
}
