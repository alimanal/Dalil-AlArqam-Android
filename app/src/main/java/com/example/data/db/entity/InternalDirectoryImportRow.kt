package com.example.data.db.entity

/** A normalized import row passed to the compact directory in bounded chunks. */
data class InternalDirectoryImportRow(
    val phoneKey: String,
    val rawPhone: String,
    val nationalDigits: String,
    val countryCode: String,
    val isValid: Boolean,
    val rawName: String,
    val normalizedName: String,
    val condensedName: String,
    val createdAt: Long
)
