package com.example

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.domain.importer.ExternalSqliteSidecarKeyStore
import com.example.domain.importer.ExternalSqliteCredentialStore
import com.example.domain.importer.ImportEngine
import com.example.domain.importer.SqliteDbImporter
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import com.example.security.AndroidKeystoreSealer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.security.SecureRandom

/**
 * Opt-in device benchmark for the production SQLCipher-backed Room import path.
 * Run on an Android emulator/device through the opt-in [sqlcipher-scale] CI step.
 */
@RunWith(AndroidJUnit4::class)
class SqlCipherImportBenchmarkTest {

    // [sqlcipher-scale] Includes encrypted sidecar and Keystore recovery instrumentation; retain the marker in CI-triggering commits.
    // [sqlcipher-scale] Validate real Android Keystore credential persistence and 100k-row SQLCipher import.

    @Test
    fun externalSqliteCredentialIsEncryptedAndSurvivesStoreRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceId = System.currentTimeMillis().coerceAtLeast(1L)
        val copiedId = sourceId + 1L
        val passphrase = "external-source-secret-${SecureRandom().nextInt()}"
        val root = File(context.noBackupFilesDir, "external-sqlite-credentials")
        val envelope = File(root, "$sourceId.bin")
        val copiedEnvelope = File(root, "$copiedId.bin")
        val store = ExternalSqliteCredentialStore(context)

        try {
            store.store(sourceId, passphrase)
            assertTrue("Encrypted credential envelope must exist", envelope.isFile)
            assertFalse(
                "Plaintext passphrase must not appear in the envelope",
                String(envelope.readBytes(), Charsets.ISO_8859_1).contains(passphrase)
            )
            assertEquals(
                "Credential must be recoverable by a fresh store instance",
                passphrase,
                ExternalSqliteCredentialStore(context).read(sourceId)
            )

            val replacementPassphrase = "replacement-secret-" + SecureRandom().nextInt()
            store.store(sourceId, replacementPassphrase)
            assertEquals(
                "Replacing an existing credential must expose the new passphrase",
                replacementPassphrase,
                ExternalSqliteCredentialStore(context).read(sourceId)
            )

            envelope.copyTo(copiedEnvelope, overwrite = true)
            assertTrue(
                "Credential envelope must be bound to its source ID",
                runCatching { ExternalSqliteCredentialStore(context).read(copiedId) }.isFailure
            )
        } finally {
            store.delete(sourceId)
            store.delete(copiedId)
        }
    }

    @Test
    fun optingOutOfRememberingExternalCredentialRemovesPreviouslySavedEnvelope() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceId = (System.currentTimeMillis() + 17L).coerceAtLeast(1L)
        val store = ExternalSqliteCredentialStore(context)
        val envelope = File(context.noBackupFilesDir, "external-sqlite-credentials/$sourceId.bin")
        try {
            store.store(sourceId, "credential-that-must-not-persist")
            assertTrue("Credential envelope should exist before opt-out cleanup", envelope.isFile)

            // Mirrors re-registering a source with the remember-in-background option disabled.
            store.delete(sourceId)

            assertFalse("Opting out must remove the old credential envelope", envelope.exists())
            assertTrue(
                "A removed credential must no longer be readable",
                runCatching { ExternalSqliteCredentialStore(context).read(sourceId) }.isFailure
            )
        } finally {
            store.delete(sourceId)
        }
    }

    @Test
    fun encryptedRoomDatabaseCanImportAndReopenWithoutPlaintextHeader() {
        // This test is invoked only by the opt-in [sqlcipher-scale] CI workflow step.
        val rowCount = BENCHMARK_ROWS

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sourceFile = File(context.cacheDir, "sqlcipher-import-source-${System.nanoTime()}.sqlite")
        val databaseName = "sqlcipher-import-${System.nanoTime()}.db"
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        var roomDatabase: DaleelDatabase? = null

        try {
            createSyntheticSource(sourceFile, rowCount)
            System.loadLibrary("sqlcipher")
            val activeDatabase = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            roomDatabase = activeDatabase

            val tables = SqliteDbImporter.inspectDatabase(sourceFile)
            val mapping = requireNotNull(SqliteDbImporter.autoSuggestMapping(tables)) {
                "Could not map the SQLCipher instrumentation fixture."
            }
            val started = System.nanoTime()
            val result = runBlocking {
                ImportEngine(activeDatabase).commitStreamingSqliteImport(
                    fileName = sourceFile.name,
                    fileUriHash = "sqlcipher-instrumentation",
                    contentHash = ImportEngine.sha256(sourceFile),
                    sourceFile = sourceFile,
                    tables = tables,
                    config = mapping,
                    expectedTotal = rowCount.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    expectedTotalRows = rowCount,
                    importTaskId = "sqlcipher-${System.nanoTime()}"
                )
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
            val dbFile = context.getDatabasePath(databaseName)
            val storedRows = activeDatabase.openHelper.writableDatabase.query(
                "SELECT COUNT(*) FROM directory_entries WHERE sourceId = ?",
                arrayOf<Any>(result.sourceId)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            assertEquals(rowCount, storedRows)
            assertEquals(rowCount.toInt(), result.insertedCount)
            val distinctPhones = activeDatabase.openHelper.writableDatabase.query(
                "SELECT COUNT(DISTINCT rawPhone) FROM directory_entries WHERE sourceId = ?",
                arrayOf<Any>(result.sourceId)
            ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
            assertEquals("Imported phone values must remain unique; no silent row collapse.", rowCount, distinctPhones)

            val header = dbFile.inputStream().use { input ->
                ByteArray(16).also { buffer ->
                    var offset = 0
                    while (offset < buffer.size) {
                        val read = input.read(buffer, offset, buffer.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                }
            }
            assertFalse(
                "SQLCipher database must not expose the SQLite plaintext header.",
                String(header, Charsets.US_ASCII).startsWith("SQLite format 3")
            )

            val dbBytes = listOf(dbFile, File(dbFile.path + "-wal"), File(dbFile.path + "-shm"))
                .filter { it.exists() }.sumOf { it.length() }
            val rate = if (elapsedMs > 0L) rowCount * 1000L / elapsedMs else 0L
            println(
                "DALEEL_SQLCIPHER_IMPORT_SCALE rows=$rowCount databaseBytes=$dbBytes " +
                    "elapsedMs=$elapsedMs recordsPerSecond=$rate"
            )

            activeDatabase.close()
            roomDatabase = null
            val reopened = Room.databaseBuilder(context, DaleelDatabase::class.java, databaseName)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(*DaleelDatabase.ALL_MIGRATIONS)
                .build()
            try {
                val reopenedRows = reopened.openHelper.writableDatabase.query(
                    "SELECT COUNT(*) FROM directory_entries WHERE sourceId = ?",
                    arrayOf<Any>(result.sourceId)
                ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }
                assertEquals(rowCount, reopenedRows)
            } finally {
                reopened.close()
            }
        } finally {
            roomDatabase?.close()
            sourceFile.delete()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun externalSidecarDatabaseAndKeystoreWrappedKeyRemainEncryptedAcrossRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testId = "912345678"
        val keyDirectory = File(context.filesDir, "sidecar-key-test-$testId")
        val sidecar = File(context.cacheDir, "sidecar-encryption-test-$testId.sqlite")
        val nameSidecar = File(context.cacheDir, "sidecar-name-encryption-test-$testId.sqlite")
        keyDirectory.deleteRecursively()
        sidecar.delete()
        nameSidecar.delete()
        File(sidecar.parentFile, sidecar.name + "-wal").delete()
        File(sidecar.parentFile, sidecar.name + "-shm").delete()
        System.loadLibrary("sqlcipher")

        try {
            val keyStore = ExternalSqliteSidecarKeyStore(
                keyDirectory,
                AndroidKeystoreSealer("daleel_test_sidecar_keystore_v1")
            )
            val key = keyStore.getOrCreateKey("$testId-phone")
            assertEquals(32, key.size)
            val nameKey = keyStore.getOrCreateKey("$testId-names")
            assertEquals(32, nameKey.size)
            assertFalse("Phone and name sidecars must use independent keys.", key.contentEquals(nameKey))
            CipherSQLiteDatabase.openOrCreateDatabase(nameSidecar, nameKey, null, null).use { db ->
                db.execSQL("CREATE TABLE private_names (normalized_name TEXT NOT NULL)")
                db.execSQL("INSERT INTO private_names(normalized_name) VALUES (?)", arrayOf<Any>("اسم خاص"))
            }
            val nameHeader = nameSidecar.inputStream().use { input -> ByteArray(16).also { input.read(it) } }
            assertFalse(
                "Name sidecar must not expose a plaintext SQLite header.",
                String(nameHeader, Charsets.US_ASCII).startsWith("SQLite format 3")
            )
            CipherSQLiteDatabase.openOrCreateDatabase(sidecar, key, null, null).use { db ->
                db.rawQuery("PRAGMA journal_mode=WAL", null).use { cursor ->
                    assertTrue("SQLCipher sidecar must enable WAL mode.", cursor.moveToFirst())
                    assertEquals("wal", cursor.getString(0).lowercase())
                }
                db.execSQL("CREATE TABLE private_index (phone TEXT NOT NULL, source_rowid INTEGER NOT NULL)")
                db.execSQL(
                    "INSERT INTO private_index(phone, source_rowid) VALUES (?, ?)",
                    arrayOf<Any>("777123456", 1L)
                )
            }

            val header = sidecar.inputStream().use { input ->
                ByteArray(16).also { bytes ->
                    var offset = 0
                    while (offset < bytes.size) {
                        val read = input.read(bytes, offset, bytes.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                }
            }
            assertFalse(
                "External sidecar must not expose a plaintext SQLite header.",
                String(header, Charsets.US_ASCII).startsWith("SQLite format 3")
            )
            val wrappedKeyFile = File(keyDirectory, "$testId-phone.key")
            assertTrue(wrappedKeyFile.isFile)
            assertFalse(
                "The persisted key envelope must not contain the raw SQLCipher key.",
                wrappedKeyFile.readBytes().contentEquals(key)
            )

            val restoredKey = ExternalSqliteSidecarKeyStore(
                keyDirectory,
                AndroidKeystoreSealer("daleel_test_sidecar_keystore_v1")
            ).getKeyOrNull("$testId-phone")
            assertArrayEquals(key, requireNotNull(restoredKey))
            CipherSQLiteDatabase.openDatabase(
                sidecar.absolutePath, requireNotNull(restoredKey), null,
                CipherSQLiteDatabase.OPEN_READONLY, null
            ).use { db ->
                val value = db.rawQuery("SELECT phone FROM private_index LIMIT 1", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    cursor.getString(0)
                }
                assertEquals("777123456", value)
            }

            val legacy = File(context.cacheDir, "legacy-plaintext-sidecar-$testId.sqlite")
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(legacy, null).use { db ->
                db.execSQL("CREATE TABLE legacy_private_data(value TEXT)")
            }
            assertTrue(ExternalSqliteSidecarKeyStore.isPlaintextSqlite(legacy))
            legacy.delete()
        } finally {
            sidecar.delete()
            nameSidecar.delete()
            File(nameSidecar.parentFile, nameSidecar.name + "-wal").delete()
            File(nameSidecar.parentFile, nameSidecar.name + "-shm").delete()
            File(sidecar.parentFile, sidecar.name + "-wal").delete()
            File(sidecar.parentFile, sidecar.name + "-shm").delete()
            keyDirectory.deleteRecursively()
        }
    }

    private fun createSyntheticSource(file: File, rowCount: Long) {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { source ->
            source.execSQL(
                "CREATE TABLE contacts (id INTEGER PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL)"
            )
            val insert = source.compileStatement(
                "INSERT INTO contacts(id, name, phone) VALUES (?, ?, ?)"
            )
            try {
                var current = 0L
                while (current < rowCount) {
                    source.beginTransaction()
                    try {
                        val end = minOf(current + 2_000L, rowCount)
                        while (current < end) {
                            insert.clearBindings()
                            insert.bindLong(1, current + 1L)
                            insert.bindString(2, "Encrypted-Name-${current % 1000L}")
                            insert.bindString(
                                3,
                                "777" + (current % 1_000_000L).toString().padStart(6, '0')
                            )
                            insert.executeInsert()
                            current++
                        }
                        source.setTransactionSuccessful()
                    } finally {
                        source.endTransaction()
                    }
                }
            } finally {
                insert.close()
            }
        }
    }

    private companion object {
        const val BENCHMARK_ROWS = 100_000L
    }
}
