package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

/** One canonical phone key is stored once in the growing internal directory. */
@Entity(
    tableName = "internal_directory_phones",
    indices = [Index(value = ["nationalDigits"])]
)
data class InternalDirectoryPhoneEntity(
    @PrimaryKey val phoneKey: String,
    @ColumnInfo(defaultValue = "''") val rawPhone: String,
    val nationalDigits: String,
    val countryCode: String,
    val isValid: Boolean,
    val createdAt: Long
)
