package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Names without a usable phone remain searchable and traceable to their source. */
@Entity(
    tableName = "internal_directory_name_only",
    foreignKeys = [
        ForeignKey(entity = ImportSourceEntity::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [
        Index(value = ["sourceId", "rawName"], unique = true),
        Index(value = ["normalizedName"]),
        Index(value = ["condensedName"]),
        Index(value = ["sourceId"])
    ]
)
data class InternalDirectoryNameOnlyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val rawName: String,
    val normalizedName: String,
    val condensedName: String
)
