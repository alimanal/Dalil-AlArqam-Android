package com.example

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.db.DaleelDatabase
import com.example.data.db.entity.SmsArchiveEntity
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import net.zetetic.database.sqlcipher.SQLiteDatabase as CipherSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom

/**
 * Verifies that a real encrypted Room database at schema version 21 upgrades to version 28.
 *
 * The test starts from the current Room schema, removes every SMS column and index introduced
 * in versions 22-28, resets user_version to 21, then opens the file through the production
 * SQLCipher-backed migration chain. This keeps the fixture faithful as new migrations are added.
 */
@RunWith(AndroidJUnit4::class)
class RoomSqlCipherMigrationTests {

    @Test
    fun encryptedVersion21DatabaseMigratesTo27WithoutLosingSmsArchiveIdentityAndKeepsLegacyUnclassified() = runBlocking {
        System.loadLibrary("sqlcipher")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "sqlcipher-room-migration-${System.nanoTime()}.db"
        val databaseFile = context.getDatabasePath(databaseName)
        val passphrase = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val archiveName = "ترحيل أرشيف SMS من الإصدار 21"
        val ownerName = "صاحب الهاتف"
        val ownerPhone = "777123456"
        val createdAt = 1_797_134_000_000L
        val updatedAt = createdAt + 1234L
        var archiveId = 0L

        try {
            // Create the current Room schema with SQLCipher and insert a row that must survive.
            val current = Room.databaseBuilder(
                context,
                DaleelDatabase::class.java,
                databaseName
            )
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addCallback(DaleelDatabase.SEED_CALLBACK)
                .build()
            try {
                current.openHelper.writableDatabase
                archiveId = current.smsArchiveDao().insertArchive(
                    SmsArchiveEntity(
                        name = archiveName,
                        ownerName = ownerName,
                        ownerPhone = ownerPhone,
                        createdAt = createdAt,
                        updatedAt = updatedAt
                    )
                )
            } finally {
                current.close()
            }

            // Recreate the version-21 SMS schema, not merely its old collectionName column.
            CipherSQLiteDatabase.openDatabase(
                databaseFile.absolutePath,
                passphrase,
                null,
                CipherSQLiteDatabase.OPEN_READWRITE,
                null
            ).use { legacy ->
                legacy.execSQL("DROP INDEX IF EXISTS index_sms_archives_collectionName_ownerPhone")
                legacy.execSQL("DROP INDEX IF EXISTS index_sms_archives_collectionId_ownerPhone")
                legacy.execSQL("DROP INDEX IF EXISTS index_sms_archives_archiveYear_archiveMonth_isPeriodContainer")
                legacy.execSQL("ALTER TABLE sms_archive_files DROP COLUMN rowReasonCountsJson")
                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN archiveNote")
                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN archiveMonth")
                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN archiveYear")
                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN isPeriodContainer")

                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN ownerPhoneAliases")
                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN collectionId")
                legacy.execSQL("ALTER TABLE sms_archives DROP COLUMN collectionName")
                legacy.execSQL("ALTER TABLE sms_messages DROP COLUMN receiverNameRaw")
                legacy.execSQL("ALTER TABLE sms_messages DROP COLUMN senderNameRaw")
                legacy.execSQL("ALTER TABLE sms_messages DROP COLUMN serviceCenterRaw")
                legacy.execSQL("ALTER TABLE sms_messages DROP COLUMN messageIdRaw")

                legacy.version = 21
                assertEquals("Fixture must represent schema version 21.", 21, legacy.version)
            }

            // The production Room builder must execute the complete 21 -> 27 migration chain.
            val migrated = Room.databaseBuilder(
                context,
                DaleelDatabase::class.java,
                databaseName
            )
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .addMigrations(*DaleelDatabase.ALL_MIGRATIONS)
                .build()
            try {
                val restored = migrated.smsArchiveDao().getArchive(archiveId)
                assertNotNull("Existing SMS archive row must survive migration.", restored)
                assertEquals(archiveName, restored?.name)
                assertEquals(ownerName, restored?.ownerName)
                assertEquals(ownerPhone, restored?.ownerPhone)
                assertEquals(createdAt, restored?.createdAt)
                assertEquals(updatedAt, restored?.updatedAt)
                assertNull(
                    "New collectionName column must default to null for legacy archives.",
                    restored?.collectionName
                )
                assertNull(
                    "New collectionId column must default to null for legacy archives.",
                    restored?.collectionId
                )
                assertEquals(
                    "Migration 24 -> 25 must preserve the existing owner phone as an alias.",
                    "|$ownerPhone|",
                    restored?.ownerPhoneAliases
                )

                val schemaVersion = migrated.openHelper.writableDatabase.query(
                    "PRAGMA user_version"
                ).use { cursor ->
                    check(cursor.moveToFirst()) { "Room did not return the database schema version." }
                    cursor.getInt(0)
                }
                assertEquals("Encrypted Room database must finish at schema version 28.", 28, schemaVersion)
                assertEquals("Legacy archives stay unclassified after migration.", false, restored?.isPeriodContainer)
                assertNull("Legacy archive year must remain null after migration.", restored?.archiveYear)
                assertNull("Legacy archive month must remain null after migration.", restored?.archiveMonth)
                assertNull("Legacy archive note must remain null after migration.", restored?.archiveNote)

                val collectionIndexCount = migrated.openHelper.writableDatabase.query(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name IN (" +
                        "'index_sms_archives_collectionName_ownerPhone'," +
                        "'index_sms_archives_collectionId_ownerPhone')"
                ).use { cursor ->
                    check(cursor.moveToFirst()) { "Index lookup returned no result." }
                    cursor.getInt(0)
                }
                assertEquals("Migrations must create both collection/owner indexes.", 2, collectionIndexCount)

                val fileColumns = mutableSetOf<String>()
                migrated.openHelper.writableDatabase.query(
                    "PRAGMA table_info(sms_archive_files)"
                ).use { cursor ->
                    val nameIndex = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) fileColumns += cursor.getString(nameIndex)
                }
                assertTrue(
                    "Migration 27 -> 28 must persist per-row exclusion reasons for each source file.",
                    "rowReasonCountsJson" in fileColumns
                )

                val messageColumns = mutableSetOf<String>()
                migrated.openHelper.writableDatabase.query(
                    "PRAGMA table_info(sms_messages)"
                ).use { cursor ->
                    val nameIndex = cursor.getColumnIndexOrThrow("name")
                    while (cursor.moveToNext()) messageColumns += cursor.getString(nameIndex)
                }
                assertEquals(
                    "Migration 23 -> 24 must add both source metadata columns.",
                    setOf("messageIdRaw", "serviceCenterRaw"),
                    messageColumns.intersect(setOf("messageIdRaw", "serviceCenterRaw"))
                )
                assertEquals(
                    "Migration 25 -> 26 must add both independent party-name columns.",
                    setOf("senderNameRaw", "receiverNameRaw"),
                    messageColumns.intersect(setOf("senderNameRaw", "receiverNameRaw"))
                )
            } finally {
                migrated.close()
            }
        } finally {
            context.deleteDatabase(databaseName)
            File(databaseFile.path + "-wal").delete()
            File(databaseFile.path + "-shm").delete()
        }
    }
}
