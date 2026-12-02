package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions

@Fts4(
    contentEntity = DirectoryEntryEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61
)
@Entity(tableName = "directory_entries_fts")
data class DirectoryEntryFtsEntity(
    val rawName: String,
    val normalizedName: String,
    val condensedName: String,
    val normalizedPhone: String,
    val nationalDigits: String
)
