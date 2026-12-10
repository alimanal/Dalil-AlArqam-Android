package com.example.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A logical view over one immutable external SQLite file.
 * Several mappings may reference the same physical source without duplicating its bytes.
 */
@Entity(
    tableName = "external_sqlite_mappings",
    foreignKeys = [
        ForeignKey(
            entity = ExternalSqliteSourceEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sourceId", "mappingKey"], unique = true),
        Index(value = ["sourceId"])
    ]
)
data class ExternalSqliteMappingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val mappingKey: String,
    val joinMode: String,
    val namesTable: String,
    val nameColumn: String,
    val namesJoinKeyColumn: String? = null,
    val phonesTable: String? = null,
    @ColumnInfo(defaultValue = "'[]'") val phoneColumnsJson: String = "[]",
    val phonesJoinKeyColumn: String? = null,
    val bridgeTable: String? = null,
    val bridgeToNamesColumn: String? = null,
    val bridgeToPhonesColumn: String? = null,
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)
