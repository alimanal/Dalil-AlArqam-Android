package com.example.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Metadata for a read-only SQLite database kept in app-private storage.
 * The source rows remain in the original staged database; they are never copied into Room.
 * Passphrases are deliberately NOT persisted here.
 */
@Entity(
    tableName = "external_sqlite_sources",
    indices = [
        Index(value = ["contentHash"], unique = true),
        Index(value = ["enabled", "createdAt"])
    ]
)
data class ExternalSqliteSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val displayName: String,
    val filePath: String,
    val contentHash: String,
    val fileSizeBytes: Long,
    val tableName: String,
    val nameColumn: String,
    val phoneColumn: String,
    @ColumnInfo(defaultValue = "'[]'") val phoneColumnsJson: String = "[]",
    val encrypted: Boolean = false,
    val enabled: Boolean = true,
    val indexingState: String = "NOT_REQUIRED",
    val nameIndexState: String = "PENDING",
    val nameLastIndexedRowId: Long? = null,
    val nameLastIndexedKey: String? = null,
    val nameIndexingProgressDone: Long = 0L,
    val nameIndexingProgressTotal: Long = 0L,
    val nameIndexError: String? = null,
    val lastIndexedRowId: Long? = null,
    val lastIndexedKey: String? = null,
    val indexingProgressDone: Long = 0L,
    val indexingProgressTotal: Long = 0L,
    val sourceRowCount: Long = 0L,
    val nonEmptyNameCount: Long = 0L,
    val nonEmptyPhoneCount: Long = 0L,
    val statisticsState: String = "PENDING",
    val statisticsUpdatedAt: Long? = null,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val lastVerifiedAt: Long? = null
)
