package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Preserves file/source provenance without duplicating the phone or name payload. */
@Entity(
    tableName = "internal_directory_origins",
    primaryKeys = ["sourceId", "nameId"],
    foreignKeys = [
        ForeignKey(entity = ImportSourceEntity::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = InternalDirectoryNameEntity::class, parentColumns = ["id"], childColumns = ["nameId"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["nameId"]), Index(value = ["sourceId"])]
)
data class InternalDirectoryOriginEntity(
    val sourceId: Long,
    val nameId: Long
)
