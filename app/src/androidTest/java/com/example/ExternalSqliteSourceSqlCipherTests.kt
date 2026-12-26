package com.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.domain.importer.SqliteSourceSearchEngine
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Verifies the production external-source search engine against an independently encrypted
 * SQLCipher file. The source is opened read/write only while creating this test fixture; all
 * production inspection and lookup calls must open it read-only and leave its bytes unchanged.
 */
@RunWith(AndroidJUnit4::class)
class ExternalSqliteSourceSqlCipherTests {

    @Test
    fun encryptedExternalSourceUsesItsOriginalPhoneIndexAndRemainsByteForByteUnchanged() {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceFile = File(context.cacheDir, "external-sqlcipher-source-${System.nanoTime()}.db")
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }

        try {
            CipherSQLiteDatabase.openDatabase(
                sourceFile.absolutePath,
                passphrase,
                null,
                CipherSQLiteDatabase.OPEN_READWRITE or CipherSQLiteDatabase.CREATE_IF_NECESSARY,
                null
            ).use { source ->
                source.execSQL(
                    "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
                )
                source.execSQL("CREATE INDEX idx_external_phone ON contacts(phone)")
                source.execSQL("INSERT INTO contacts(id, name, phone) VALUES (1, 'Ahmed', '+967771111111')")
                source.execSQL("INSERT INTO contacts(id, name, phone) VALUES (2, 'Ali', '+967772222222')")
                source.execSQL("INSERT INTO contacts(id, name, phone) VALUES (3, 'Ahmed', '+967771111111')")
            }

            val sourceHashBefore = sha256(sourceFile)
            assertFalse("Encrypted SQLCipher files must not be mistaken for plaintext SQLite.", SqliteSourceSearchEngineHasPlaintextHeader(sourceFile))

            val columns = SqliteSourceSearchEngine.inspectTableColumns(sourceFile, "contacts", passphrase)
            assertTrue(columns.containsAll(listOf("id", "name", "phone")))
            val indexes = SqliteSourceSearchEngine.inspectIndexes(sourceFile, "contacts", passphrase)
            assertTrue(indexes.any { it.name == "idx_external_phone" && it.columns.firstOrNull() == "phone" })
            assertTrue(SqliteSourceSearchEngine.hasLeadingIndex(sourceFile, "contacts", "phone", passphrase))

            val page = SqliteSourceSearchEngine.searchPage(
                file = sourceFile,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "+967771111111",
                mode = SqliteSourceSearchEngine.MatchMode.EXACT,
                pageSize = 10,
                passphrase = passphrase,
                requireIndex = true
            )
            assertTrue(page.usesIndex)
            assertEquals(2, page.rows.size)
            assertTrue(page.rows.all { it.name == "Ahmed" })

            val frequencies = SqliteSourceSearchEngine.exactNameFrequencies(
                file = sourceFile,
                tableName = "contacts",
                nameColumn = "name",
                valueColumn = "phone",
                queryText = "+967771111111",
                limit = 10,
                passphrase = passphrase,
                requireIndex = true
            )
            assertEquals(1, frequencies.size)
            assertEquals("Ahmed", frequencies.single().name)
            assertEquals(2L, frequencies.single().occurrences)

            var wrongPassphraseRejected = false
            try {
                SqliteSourceSearchEngine.inspectTableColumns(sourceFile, "contacts", "incorrect-passphrase")
            } catch (_: Exception) {
                wrongPassphraseRejected = true
            }
            assertTrue("An incorrect SQLCipher passphrase must not return source schema or data.", wrongPassphraseRejected)
            assertEquals(
                "Production external-source inspection and search must not mutate the source database.",
                sourceHashBefore,
                sha256(sourceFile)
            )
        } finally {
            passphrase.toCharArray().fill('\u0000')
            sourceFile.delete()
            File(sourceFile.path + "-wal").delete()
            File(sourceFile.path + "-shm").delete()
        }
    }

    private fun SqliteSourceSearchEngineHasPlaintextHeader(file: File): Boolean {
        val header = ByteArray(16)
        file.inputStream().use { input ->
            if (input.read(header) < header.size) return false
        }
        return header.contentEquals("SQLite format 3\u0000".toByteArray(Charsets.US_ASCII))
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
