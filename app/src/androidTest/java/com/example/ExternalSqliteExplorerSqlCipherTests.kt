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
