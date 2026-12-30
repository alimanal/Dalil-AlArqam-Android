package com.example.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sms_archive_files",
    foreignKeys = [
        ForeignKey(
            entity = SmsArchiveEntity::class,
            parentColumns = ["id"],
            childColumns = ["archiveId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["archiveId", "importedAt"]),
        Index(value = ["archiveId", "contentHash"])
    ]
)
data class SmsArchiveFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val archiveId: Long,
    val fileName: String,
    val contentHash: String,
    val importedAt: Long,
    val totalRows: Long = 0,
    val importedRows: Long = 0,
    val excludedRows: Long = 0,
    val invalidRows: Long = 0,
    val reviewRows: Long = 0,
    @ColumnInfo(defaultValue = "'{}'") val rowReasonCountsJson: String = "{}",
    val status: String = "IMPORTED"
)
