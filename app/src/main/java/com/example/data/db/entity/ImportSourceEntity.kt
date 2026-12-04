package com.example.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "import_sources",
    indices = [
        Index(value = ["fileName"]),
        Index(value = ["fileUriHash"]),
        Index(value = ["contentHash"]),
        Index(value = ["importTaskId"], unique = true),
        Index(value = ["sourceType"])
    ]
)
data class ImportSourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val fileUriHash: String,
    val contentHash: String,
    /** WorkManager UUID makes a committed SQLite import idempotent across retries. */
    val importTaskId: String? = null,
    val sourceType: String, // XLSX, XLS, CSV, SQLITE_DB, VCF, MANUAL
    val sheetOrTableCount: Int,
    val totalRecordsImported: Int,
    val validPhoneCount: Int,
    val invalidPhoneCount: Int,
    val nameOnlyCount: Int,
    val importedAt: Long = System.currentTimeMillis(),
    val lastReimportedAt: Long? = null
)
