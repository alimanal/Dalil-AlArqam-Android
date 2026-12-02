package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "exception_numbers",
    indices = [Index(value = ["normalizedPhone"], unique = true)]
)
data class ExceptionNumberEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rawPhone: String,
    val normalizedPhone: String,
    val label: String,
    val suppressCallerPopup: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)
