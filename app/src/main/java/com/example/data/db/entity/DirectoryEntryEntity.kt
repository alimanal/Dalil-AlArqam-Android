package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "directory_entries",
    foreignKeys = [
        ForeignKey(
            entity = ImportSourceEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["sourceId"]),
        Index(value = ["categoryId"]),
        Index(value = ["normalizedPhone"]),
        Index(value = ["nationalDigits"]),
        Index(value = ["normalizedName"]),
        Index(value = ["condensedName"]),
        Index(value = ["hasPhone"]),
        Index(value = ["isValidPhone"]),
        Index(value = ["isYemeni"]),
        Index(value = ["isInternational"]),
        Index(value = ["recordFingerprint"])
    ]
)
data class DirectoryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceId: Long,
    val rawName: String,
    val normalizedName: String,
    val condensedName: String,
    val rawPhone: String,
    val normalizedPhone: String,
    val nationalDigits: String,
    val countryCode: String,
    val isYemeni: Boolean,
    val isInternational: Boolean,
    val isValidPhone: Boolean,
    val hasPhone: Boolean,
    val phoneValidationReason: String,
    val sheetOrTableName: String,
    val rowNumber: Int,
    val sourceColumnName: String,
    val categoryId: Long? = null,
    val recordFingerprint: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
