package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Retains source provenance (and that source's original phone spelling) for each compact phone. */
@Entity(
    tableName = "internal_directory_phone_origins",
    primaryKeys = ["sourceId", "phoneKey", "rawPhone"],
    foreignKeys = [
        ForeignKey(entity = ImportSourceEntity::class, parentColumns = ["id"], childColumns = ["sourceId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = InternalDirectoryPhoneEntity::class, parentColumns = ["phoneKey"], childColumns = ["phoneKey"], onDelete = ForeignKey.CASCADE)
    ],
    indices = [Index(value = ["phoneKey"]), Index(value = ["sourceId"])]
)
data class InternalDirectoryPhoneOriginEntity(
    val sourceId: Long,
    val phoneKey: String,
    val rawPhone: String
)
