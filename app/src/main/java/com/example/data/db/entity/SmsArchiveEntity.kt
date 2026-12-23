package com.example.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sms_archives",
    indices = [Index(value = ["name"]), Index(value = ["collectionName", "ownerPhone"]), Index(value = ["collectionId", "ownerPhone"]), Index(value = ["archiveYear", "archiveMonth", "isPeriodContainer"])]
)
data class SmsArchiveEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Folder/archive label shown to the user. Archives are never merged. */
    val name: String,
    /** Persistable SAF tree URI string, when the archive was created from a folder. */
    val folderUri: String? = null,
    val ownerName: String? = null,
    val ownerPhone: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    /** Optional in-app archive collection, e.g. "تفريغات عام 2020". */
    val collectionName: String? = null,
    /** Stable identity of the selected SAF root, independent from its editable display name. */
    val collectionId: String? = null,
    /** All verified phone aliases belonging to this handset, pipe-delimited and normalized. */
    @ColumnInfo(defaultValue = "''") val ownerPhoneAliases: String = "",
    /** True only for an explicitly created year/month path; it is not a handset archive. */
    @ColumnInfo(defaultValue = "0") val isPeriodContainer: Boolean = false,
    /** Null year/month keeps pre-existing or intentionally unclassified archives visible as general. */
    val archiveYear: Int? = null,
    val archiveMonth: Int? = null,
    val archiveNote: String? = null
)
