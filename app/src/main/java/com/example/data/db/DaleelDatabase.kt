package com.example.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.db.dao.AppMetaDao
import com.example.data.db.dao.CategoryDao
import com.example.data.db.dao.DirectoryDao
import com.example.data.db.dao.ExceptionDao
import com.example.data.db.dao.ExternalSqliteSourceDao
import com.example.data.db.dao.ExternalSqliteMappingDao
import com.example.data.db.dao.ImportSourceDao
import com.example.data.db.dao.InternalDirectoryDao
import com.example.data.db.dao.SmsArchiveDao
import com.example.data.db.entity.AppMetaEntity
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.DirectoryEntryFtsEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.data.db.entity.ExternalSqliteMappingEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.entity.InternalDirectoryPhoneEntity
import com.example.data.db.entity.InternalDirectoryPhoneOriginEntity
import com.example.data.db.entity.InternalDirectoryNameEntity
import com.example.data.db.entity.InternalDirectoryNameOnlyEntity
import com.example.data.db.entity.InternalDirectoryOriginEntity
import com.example.data.db.entity.InternalDirectoryNameFtsEntity
import com.example.data.db.entity.InternalDirectoryNameOnlyFtsEntity
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity

@Database(
    entities = [
        DirectoryEntryEntity::class,
        DirectoryEntryFtsEntity::class,
        ImportSourceEntity::class,
        CategoryEntity::class,
        ExceptionNumberEntity::class,
        AppMetaEntity::class,
        ExternalSqliteSourceEntity::class,
        ExternalSqliteMappingEntity::class,
        InternalDirectoryPhoneEntity::class,
        InternalDirectoryPhoneOriginEntity::class,
        InternalDirectoryNameEntity::class,
        InternalDirectoryOriginEntity::class,
        InternalDirectoryNameOnlyEntity::class,
        InternalDirectoryNameFtsEntity::class,
        InternalDirectoryNameOnlyFtsEntity::class,
        SmsArchiveEntity::class,
        SmsArchiveFileEntity::class,
        SmsMessageEntity::class
    ],
    version = 28,
    exportSchema = true
)
abstract class DaleelDatabase : RoomDatabase() {
    abstract fun directoryDao(): DirectoryDao
    abstract fun importSourceDao(): ImportSourceDao
    abstract fun categoryDao(): CategoryDao
    abstract fun exceptionDao(): ExceptionDao
    abstract fun externalSqliteSourceDao(): ExternalSqliteSourceDao
    abstract fun externalSqliteMappingDao(): ExternalSqliteMappingDao
    abstract fun appMetaDao(): AppMetaDao
    abstract fun internalDirectoryDao(): InternalDirectoryDao
    abstract fun smsArchiveDao(): SmsArchiveDao

    companion object {
        const val DATABASE_NAME = "daleel_alarqam_encrypted.db"

        val DEFAULT_CATEGORIES = listOf(
            CategoryEntity(name = "أفراد", colorHex = "#0E6B5E", iconName = "person", isDefault = true),
            CategoryEntity(name = "شركات", colorHex = "#1E5F8A", iconName = "business", isDefault = true),
            CategoryEntity(name = "مؤسسات", colorHex = "#7D5D18", iconName = "apartment", isDefault = true),
            CategoryEntity(name = "جهات أخرى", colorHex = "#5A5A6E", iconName = "label", isDefault = true)
        )

        // Additive migration: existing directory and import data remain untouched.
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS external_sqlite_sources (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "displayName TEXT NOT NULL, filePath TEXT NOT NULL, contentHash TEXT NOT NULL, " +
                    "fileSizeBytes INTEGER NOT NULL, tableName TEXT NOT NULL, nameColumn TEXT NOT NULL, " +
                    "phoneColumn TEXT NOT NULL, encrypted INTEGER NOT NULL, enabled INTEGER NOT NULL, " +
                    "indexingState TEXT NOT NULL, lastIndexedRowId INTEGER, lastError TEXT, " +
                    "createdAt INTEGER NOT NULL, lastVerifiedAt INTEGER)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_external_sqlite_sources_contentHash ON external_sqlite_sources(contentHash)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_external_sqlite_sources_enabled_createdAt ON external_sqlite_sources(enabled, createdAt)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN lastIndexedKey TEXT")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN indexingProgressDone INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN indexingProgressTotal INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN sourceRowCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nonEmptyNameCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nonEmptyPhoneCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN statisticsState TEXT NOT NULL DEFAULT 'PENDING'")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN statisticsUpdatedAt INTEGER")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nameIndexState TEXT NOT NULL DEFAULT 'PENDING'")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nameLastIndexedRowId INTEGER")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nameLastIndexedKey TEXT")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nameIndexingProgressDone INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nameIndexingProgressTotal INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN nameIndexError TEXT")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE import_sources ADD COLUMN importTaskId TEXT")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_import_sources_importTaskId` " +
                        "ON `import_sources` (`importTaskId`)"
                )
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                createSqliteImportStagingTables(db)
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val hasCursorColumn = db.query("PRAGMA table_info(daleel_import_checkpoints)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIndex) == "sourceCursorKey") found = true
                    }
                    found
                }
                if (!hasCursorColumn) {
                    db.execSQL("ALTER TABLE daleel_import_checkpoints ADD COLUMN sourceCursorKey INTEGER")
                }
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val hasCursorTokenColumn = db.query("PRAGMA table_info(daleel_import_checkpoints)").use { cursor ->
                    val nameIndex = cursor.getColumnIndex("name")
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIndex) == "sourceCursorToken") found = true
                    }
                    found
                }
                if (!hasCursorTokenColumn) {
                    db.execSQL("ALTER TABLE daleel_import_checkpoints ADD COLUMN sourceCursorToken TEXT")
                }
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS internal_directory_phones (
                        phoneKey TEXT NOT NULL PRIMARY KEY,
                        nationalDigits TEXT NOT NULL,
                        countryCode TEXT NOT NULL,
                        isValid INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_phones_nationalDigits ON internal_directory_phones(nationalDigits)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS internal_directory_names (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        phoneKey TEXT NOT NULL,
                        rawName TEXT NOT NULL,
                        normalizedName TEXT NOT NULL,
                        condensedName TEXT NOT NULL,
                        FOREIGN KEY(phoneKey) REFERENCES internal_directory_phones(phoneKey) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_internal_directory_names_phoneKey_rawName ON internal_directory_names(phoneKey, rawName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_names_normalizedName ON internal_directory_names(normalizedName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_names_condensedName ON internal_directory_names(condensedName)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS internal_directory_name_only (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sourceId INTEGER NOT NULL,
                        rawName TEXT NOT NULL,
                        normalizedName TEXT NOT NULL,
                        condensedName TEXT NOT NULL,
                        FOREIGN KEY(sourceId) REFERENCES import_sources(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_name_only_normalizedName ON internal_directory_name_only(normalizedName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_name_only_condensedName ON internal_directory_name_only(condensedName)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_name_only_sourceId ON internal_directory_name_only(sourceId)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS internal_directory_origins (
                        sourceId INTEGER NOT NULL,
                        nameId INTEGER NOT NULL,
                        PRIMARY KEY(sourceId, nameId),
                        FOREIGN KEY(sourceId) REFERENCES import_sources(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(nameId) REFERENCES internal_directory_names(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_origins_nameId ON internal_directory_origins(nameId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_origins_sourceId ON internal_directory_origins(sourceId)")

                db.execSQL("""
                    CREATE VIRTUAL TABLE IF NOT EXISTS internal_directory_names_fts
                    USING FTS4(rawName, normalizedName, condensedName, phoneKey,
                        content='internal_directory_names', tokenize=unicode61)
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_names_fts_BEFORE_UPDATE
                    BEFORE UPDATE ON internal_directory_names BEGIN
                        DELETE FROM internal_directory_names_fts WHERE docid=old.rowid;
                    END
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_names_fts_AFTER_UPDATE
                    AFTER UPDATE ON internal_directory_names BEGIN
                        INSERT INTO internal_directory_names_fts(docid, rawName, normalizedName, condensedName, phoneKey)
                        VALUES (new.rowid, new.rawName, new.normalizedName, new.condensedName, new.phoneKey);
                    END
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_names_fts_AFTER_DELETE
                    AFTER DELETE ON internal_directory_names BEGIN
                        DELETE FROM internal_directory_names_fts WHERE docid=old.rowid;
                    END
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_names_fts_AFTER_INSERT
                    AFTER INSERT ON internal_directory_names BEGIN
                        INSERT INTO internal_directory_names_fts(docid, rawName, normalizedName, condensedName, phoneKey)
                        VALUES (new.rowid, new.rawName, new.normalizedName, new.condensedName, new.phoneKey);
                    END
                """.trimIndent())
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Keep one exact name per source. Older rows are retained deterministically.
                db.execSQL("""
                    DELETE FROM internal_directory_name_only
                    WHERE id NOT IN (
                        SELECT MIN(id)
                        FROM internal_directory_name_only
                        GROUP BY sourceId, rawName
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_internal_directory_name_only_sourceId_rawName " +
                        "ON internal_directory_name_only(sourceId, rawName)"
                )
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Legacy rows keep phoneColumn as their fallback; new rows store the selected list.
                db.execSQL("ALTER TABLE external_sqlite_sources ADD COLUMN phoneColumnsJson TEXT NOT NULL DEFAULT '[]'")
            }
        }


        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS external_sqlite_mappings (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        sourceId INTEGER NOT NULL,
                        mappingKey TEXT NOT NULL,
                        joinMode TEXT NOT NULL,
                        namesTable TEXT NOT NULL,
                        nameColumn TEXT NOT NULL,
                        namesJoinKeyColumn TEXT,
                        phonesTable TEXT,
                        phoneColumnsJson TEXT NOT NULL DEFAULT '[]',
                        phonesJoinKeyColumn TEXT,
                        bridgeTable TEXT,
                        bridgeToNamesColumn TEXT,
                        bridgeToPhonesColumn TEXT,
                        enabled INTEGER NOT NULL DEFAULT 1,
                        createdAt INTEGER NOT NULL,
                        FOREIGN KEY(sourceId) REFERENCES external_sqlite_sources(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_external_sqlite_mappings_sourceId_mappingKey " +
                        "ON external_sqlite_mappings(sourceId, mappingKey)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_external_sqlite_mappings_sourceId " +
                        "ON external_sqlite_mappings(sourceId)"
                )

                // Preserve every existing source as a single-table mapping without touching
                // the original SQLite file or creating a second physical copy.
                db.execSQL("""
                    INSERT OR IGNORE INTO external_sqlite_mappings (
                        sourceId, mappingKey, joinMode, namesTable, nameColumn,
                        phoneColumnsJson, enabled, createdAt
                    )
                    SELECT id,
                           'legacy:' || id,
                           'SINGLE_TABLE',
                           tableName,
                           nameColumn,
                           COALESCE(NULLIF(phoneColumnsJson, ''), '[]'),
                           enabled,
                           createdAt
                    FROM external_sqlite_sources
                """.trimIndent())
            }
        }

        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE internal_directory_phones ADD COLUMN rawPhone TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS internal_directory_phone_origins (
                        sourceId INTEGER NOT NULL,
                        phoneKey TEXT NOT NULL,
                        rawPhone TEXT NOT NULL,
                        PRIMARY KEY(sourceId, phoneKey),
                        FOREIGN KEY(sourceId) REFERENCES import_sources(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(phoneKey) REFERENCES internal_directory_phones(phoneKey)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_phone_origins_phoneKey ON internal_directory_phone_origins(phoneKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_phone_origins_sourceId ON internal_directory_phone_origins(sourceId)")
            }
        }

        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE VIRTUAL TABLE IF NOT EXISTS internal_directory_name_only_fts
                    USING FTS4(rawName, normalizedName, condensedName,
                        content='internal_directory_name_only', tokenize=unicode61)
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_name_only_fts_BEFORE_UPDATE
                    BEFORE UPDATE ON internal_directory_name_only BEGIN
                        DELETE FROM internal_directory_name_only_fts WHERE docid=old.rowid;
                    END
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_name_only_fts_AFTER_UPDATE
                    AFTER UPDATE ON internal_directory_name_only BEGIN
                        INSERT INTO internal_directory_name_only_fts(docid, rawName, normalizedName, condensedName)
                        VALUES (new.rowid, new.rawName, new.normalizedName, new.condensedName);
                    END
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_name_only_fts_AFTER_DELETE
                    AFTER DELETE ON internal_directory_name_only BEGIN
                        DELETE FROM internal_directory_name_only_fts WHERE docid=old.rowid;
                    END
                """.trimIndent())
                db.execSQL("""
                    CREATE TRIGGER IF NOT EXISTS room_fts_content_sync_internal_directory_name_only_fts_AFTER_INSERT
                    AFTER INSERT ON internal_directory_name_only BEGIN
                        INSERT INTO internal_directory_name_only_fts(docid, rawName, normalizedName, condensedName)
                        VALUES (new.rowid, new.rawName, new.normalizedName, new.condensedName);
                    END
                """.trimIndent())
                db.execSQL("INSERT INTO internal_directory_name_only_fts(internal_directory_name_only_fts) VALUES('rebuild')")
            }
        }

        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Preserve existing provenance while allowing multiple raw spellings
                // for the same canonical phone and source.
                db.execSQL("""
                    CREATE TABLE internal_directory_phone_origins_v18 (
                        sourceId INTEGER NOT NULL,
                        phoneKey TEXT NOT NULL,
                        rawPhone TEXT NOT NULL,
                        PRIMARY KEY(sourceId, phoneKey, rawPhone),
                        FOREIGN KEY(sourceId) REFERENCES import_sources(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(phoneKey) REFERENCES internal_directory_phones(phoneKey)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT OR IGNORE INTO internal_directory_phone_origins_v18
                        (sourceId, phoneKey, rawPhone)
                    SELECT sourceId, phoneKey, rawPhone FROM internal_directory_phone_origins
                """.trimIndent())
                db.execSQL("DROP TABLE internal_directory_phone_origins")
                db.execSQL("ALTER TABLE internal_directory_phone_origins_v18 RENAME TO internal_directory_phone_origins")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_phone_origins_phoneKey ON internal_directory_phone_origins(phoneKey)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_internal_directory_phone_origins_sourceId ON internal_directory_phone_origins(sourceId)")
            }
        }

        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS sms_archives (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, folderUri TEXT, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sms_archives_name ON sms_archives(name)")
                db.execSQL("CREATE TABLE IF NOT EXISTS sms_archive_files (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, archiveId INTEGER NOT NULL, fileName TEXT NOT NULL, contentHash TEXT NOT NULL, importedAt INTEGER NOT NULL, totalRows INTEGER NOT NULL, importedRows INTEGER NOT NULL, excludedRows INTEGER NOT NULL, invalidRows INTEGER NOT NULL, reviewRows INTEGER NOT NULL, status TEXT NOT NULL, FOREIGN KEY(archiveId) REFERENCES sms_archives(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sms_archive_files_archiveId_importedAt ON sms_archive_files(archiveId, importedAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sms_archive_files_archiveId_contentHash ON sms_archive_files(archiveId, contentHash)")
                db.execSQL("CREATE TABLE IF NOT EXISTS sms_messages (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, archiveId INTEGER NOT NULL, sourceFileId INTEGER NOT NULL, sheetName TEXT NOT NULL, rowNumber INTEGER NOT NULL, senderRaw TEXT NOT NULL, receiverRaw TEXT NOT NULL, senderNormalized TEXT NOT NULL, receiverNormalized TEXT NOT NULL, body TEXT NOT NULL, timestampMs INTEGER NOT NULL, importDecision TEXT NOT NULL, decisionReason TEXT NOT NULL, importedAt INTEGER NOT NULL, FOREIGN KEY(archiveId) REFERENCES sms_archives(id) ON UPDATE NO ACTION ON DELETE CASCADE, FOREIGN KEY(sourceFileId) REFERENCES sms_archive_files(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sms_messages_archiveId_senderNormalized_timestampMs ON sms_messages(archiveId, senderNormalized, timestampMs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sms_messages_archiveId_receiverNormalized_timestampMs ON sms_messages(archiveId, receiverNormalized, timestampMs)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sms_messages_sourceFileId_sheetName_rowNumber ON sms_messages(sourceFileId, sheetName, rowNumber)")
            }
        }

        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Replace the single-endpoint indexes with pair-aware covering indexes.
                // Their leading archive/endpoint columns also serve one-sided conversation lookup.
                db.execSQL("DROP INDEX IF EXISTS index_sms_messages_archiveId_senderNormalized_timestampMs")
                db.execSQL("DROP INDEX IF EXISTS index_sms_messages_archiveId_receiverNormalized_timestampMs")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sms_messages_archiveId_senderNormalized_receiverNormalized_timestampMs_id " +
                        "ON sms_messages(archiveId, senderNormalized, receiverNormalized, timestampMs, id)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sms_messages_archiveId_receiverNormalized_senderNormalized_timestampMs_id " +
                        "ON sms_messages(archiveId, receiverNormalized, senderNormalized, timestampMs, id)"
                )
            }
        }


        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN ownerName TEXT")
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN ownerPhone TEXT")
                db.execSQL("ALTER TABLE sms_messages ADD COLUMN peerNameRaw TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN collectionName TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_sms_archives_collectionName_ownerPhone ON sms_archives(collectionName, ownerPhone)")
            }
        }

        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN collectionId TEXT")
                db.execSQL(
                    "UPDATE sms_archives SET collectionId = 'legacy:' || collectionName " +
                        "WHERE collectionName IS NOT NULL AND TRIM(collectionName) != ''"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sms_archives_collectionId_ownerPhone " +
                        "ON sms_archives(collectionId, ownerPhone)"
                )
            }
        }

        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_messages ADD COLUMN messageIdRaw TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sms_messages ADD COLUMN serviceCenterRaw TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN ownerPhoneAliases TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE sms_archives SET ownerPhoneAliases = '|' || ownerPhone || '|' WHERE ownerPhone IS NOT NULL AND TRIM(ownerPhone) != ''")
            }
        }

        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_messages ADD COLUMN senderNameRaw TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sms_messages ADD COLUMN receiverNameRaw TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN isPeriodContainer INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN archiveYear INTEGER")
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN archiveMonth INTEGER")
                db.execSQL("ALTER TABLE sms_archives ADD COLUMN archiveNote TEXT")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_sms_archives_archiveYear_archiveMonth_isPeriodContainer " +
                        "ON sms_archives(archiveYear, archiveMonth, isPeriodContainer)"
                )
            }
        }

        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sms_archive_files ADD COLUMN rowReasonCountsJson TEXT NOT NULL DEFAULT '{}'")
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28
        )

        private fun createSqliteImportStagingTables(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS daleel_import_checkpoints (
                    taskId TEXT NOT NULL PRIMARY KEY,
                    scannedRows INTEGER NOT NULL DEFAULT 0,
                    sourceCursorKey INTEGER,
                    sourceCursorToken TEXT,
                    stagedEntries INTEGER NOT NULL DEFAULT 0,
                    validPhonesCount INTEGER NOT NULL DEFAULT 0,
                    invalidPhonesCount INTEGER NOT NULL DEFAULT 0,
                    nameOnlyCount INTEGER NOT NULL DEFAULT 0,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS daleel_import_staging (
                    taskId TEXT NOT NULL,
                    sequence INTEGER NOT NULL,
                    sourceId INTEGER NOT NULL,
                    rawName TEXT NOT NULL,
                    normalizedName TEXT NOT NULL,
                    condensedName TEXT NOT NULL,
                    rawPhone TEXT NOT NULL,
                    normalizedPhone TEXT NOT NULL,
                    nationalDigits TEXT NOT NULL,
                    countryCode TEXT NOT NULL,
                    isYemeni INTEGER NOT NULL,
                    isInternational INTEGER NOT NULL,
                    isValidPhone INTEGER NOT NULL,
                    hasPhone INTEGER NOT NULL,
                    phoneValidationReason TEXT NOT NULL,
                    sheetOrTableName TEXT NOT NULL,
                    rowNumber INTEGER NOT NULL,
                    sourceColumnName TEXT NOT NULL,
                    categoryId INTEGER,
                    recordFingerprint TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    PRIMARY KEY(taskId, sequence)
                )
                """.trimIndent()
            )
        }

        val SEED_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                createSqliteImportStagingTables(db)
                val now = System.currentTimeMillis()
                DEFAULT_CATEGORIES.forEach { cat ->
                    db.execSQL(
                        """
                        INSERT OR IGNORE INTO categories (name, colorHex, iconName, isDefault, createdAt)
                        VALUES (?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any>(cat.name, cat.colorHex, cat.iconName, if (cat.isDefault) 1 else 0, now)
                    )
                }
            }
        }
    }
}
