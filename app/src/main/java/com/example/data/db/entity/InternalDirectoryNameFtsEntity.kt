package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions

/** SQLite-maintained full-text index; updated transactionally with name rows. */
@Fts4(
    contentEntity = InternalDirectoryNameEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61
)
@Entity(tableName = "internal_directory_names_fts")
data class InternalDirectoryNameFtsEntity(
    val rawName: String,
    val normalizedName: String,
    val condensedName: String,
    val phoneKey: String
)
