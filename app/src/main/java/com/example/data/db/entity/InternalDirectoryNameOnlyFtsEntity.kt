package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions

/** Full-text index for names imported without a phone number. */
@Fts4(
    contentEntity = InternalDirectoryNameOnlyEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61
)
@Entity(tableName = "internal_directory_name_only_fts")
data class InternalDirectoryNameOnlyFtsEntity(
    val rawName: String,
    val normalizedName: String,
    val condensedName: String
)
