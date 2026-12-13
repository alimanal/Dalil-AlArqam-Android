package com.example

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.SmsArchiveEntity
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Generates a tiny Room database using the legacy SQLCipher 4.6.1 runtime.
 *
 * CI extracts the encrypted file after this instrumentation test and feeds the
 * exact bytes to a separate verification run using SQLCipher 4.21.0.
 */
@RunWith(AndroidJUnit4::class)
class SqlCipherLegacyFixtureGeneratorTest {

    @Test
    fun generateEncryptedRoom22FixtureWithSqlCipher461() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "legacy-fixture-source-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val passphrase = FIXTURE_PASSPHRASE.toByteArray(Charsets.UTF_8)
        val output = File(context.filesDir, FIXTURE_FILE_NAME)

        try {
            val database = Room.databaseBuilder(
                context,
                DaleelDatabase::class.java,
                databaseName
            )
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()

            try {
                database.openHelper.writableDatabase
                database.smsArchiveDao().insertArchive(
                    SmsArchiveEntity(
                        name = "Legacy SQLCipher 4.6.1 compatibility fixture",
                        ownerName = "مالك قاعدة الاختبار",
                        ownerPhone = "777123456",
                        createdAt = 1_797_134_000_000L,
                        updatedAt = 1_797_134_001_000L,
                        collectionName = "fixture-legacy-4.6.1"
                    )
                )
                database.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
                    assertTrue("WAL checkpoint must return a result.", cursor.moveToFirst())
                }
            } finally {
                database.close()
            }

            assertTrue("Legacy SQLCipher database must be created.", databaseFile.isFile)
            val header = databaseFile.inputStream().use { input -> ByteArray(16).also { input.read(it) } }
            assertFalse(
                "Legacy SQLCipher fixture must not expose a plaintext SQLite header.",
                String(header, Charsets.US_ASCII).startsWith("SQLite format 3")
            )
            output.delete()
            databaseFile.copyTo(output, overwrite = true)
            assertTrue("Fixture must be extracted from the app's private files directory.", output.isFile)
            assertTrue("Fixture must be non-empty.", output.length() > 0L)
        } finally {
            context.deleteDatabase(databaseName)
            File(databaseFile.path + "-wal").delete()
            File(databaseFile.path + "-shm").delete()
        }
    }

    private companion object {
        const val FIXTURE_PASSPHRASE = "Daleel-SQLCipher-4.6.1-Fixture-Only"
        const val FIXTURE_FILE_NAME = "sqlcipher-4.6.1-room22-legacy-fixture.db"
    }
}
