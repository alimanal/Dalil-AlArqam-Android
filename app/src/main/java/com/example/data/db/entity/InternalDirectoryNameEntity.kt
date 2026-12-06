package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Distinct exact name variant attached to one phone; trimming is the only dedupe rule. */
@Entity(
    tableName = "internal_directory_names",
    foreignKeys = [
        ForeignKey(
            entity = InternalDirectoryPhoneEntity::class,
            parentColumns = ["phoneKey"],
            childColumns = ["phoneKey"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["phoneKey", "rawName"], unique = true),
        Index(value = ["normalizedName"]),
        Index(value = ["condensedName"])
    ]
)
data class InternalDirectoryNameEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val phoneKey: String,
    val rawName: String,
    val normalizedName: String,
    val condensedName: String
)
