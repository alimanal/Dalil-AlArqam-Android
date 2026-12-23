package com.example.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sms_messages",
    foreignKeys = [
        ForeignKey(
            entity = SmsArchiveEntity::class,
            parentColumns = ["id"],
            childColumns = ["archiveId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SmsArchiveFileEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceFileId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["archiveId", "senderNormalized", "receiverNormalized", "timestampMs", "id"]),
        Index(value = ["archiveId", "receiverNormalized", "senderNormalized", "timestampMs", "id"]),
        Index(value = ["sourceFileId", "sheetName", "rowNumber"], unique = true)
    ]
)
data class SmsMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val archiveId: Long,
    val sourceFileId: Long,
    val sheetName: String,
    val rowNumber: Long,
    val senderRaw: String,
    val receiverRaw: String,
    val senderNormalized: String,
    val receiverNormalized: String,
    val body: String,
    val timestampMs: Long,
    /** KEEP or REVIEW; excluded messages are counted but not stored in this table. */
    val importDecision: String = "KEEP",
    val decisionReason: String = "PERSONAL_OR_UNCLASSIFIED",
    val importedAt: Long,
    @ColumnInfo(defaultValue = "''") val peerNameRaw: String = "",
    @ColumnInfo(defaultValue = "''") val senderNameRaw: String = "",
    @ColumnInfo(defaultValue = "''") val receiverNameRaw: String = "",
    @ColumnInfo(defaultValue = "''") val messageIdRaw: String = "",
    @ColumnInfo(defaultValue = "''") val serviceCenterRaw: String = ""
)
