package com.example.data.db.dao

import android.database.Cursor
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import java.text.Normalizer
import java.util.IdentityHashMap
import java.util.Locale
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import kotlinx.coroutines.flow.Flow

data class SmsArchiveOverview(
    val id: Long,
    val name: String,
    val folderUri: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val ownerName: String?,
    val ownerPhone: String?,
    val fileCount: Int,
    val messageCount: Long,
    val collectionName: String? = null,
    val collectionId: String? = null,
    val isPeriodContainer: Boolean = false,
    val archiveYear: Int? = null,
    val archiveMonth: Int? = null,
    val archiveNote: String? = null
)

data class SmsConversationSummary(
    val peerPhone: String,
    val lastTimestamp: Long,
    val messageCount: Long,
    val lastMessageBody: String,
    val peerName: String? = null
)

data class SmsArchiveAssociation(
    val archiveId: Long,
    val archiveName: String,
    val sourceFileId: Long,
    val sourceFileName: String,
    val peerPhone: String,
    val lastTimestamp: Long,
    val messageCount: Long,
    val lastMessageBody: String,
    val peerName: String?,
    val ownerName: String? = null,
    val ownerPhone: String? = null
)

data class SmsMessageSearchHit(
    val messageId: Long,
    val archiveId: Long,
    val archiveName: String,
    val sourceFileId: Long,
    val sourceFileName: String,
    val senderRaw: String,
    val receiverRaw: String,
    val senderNormalized: String,
    val receiverNormalized: String,
    val body: String,
    val timestampMs: Long,
    val peerNameRaw: String
)

data class SmsArchiveFolderDeletionSummary(
    val year: Int,
    val month: Int?,
    val folderCount: Int,
    val archiveCount: Int,
    val messageCount: Long
)

data class SmsPhoneReferenceCandidate(
    val messageId: Long,
    val archiveId: Long,
    val archiveName: String,
    val sourceFileId: Long,
    val sourceFileName: String,
    val senderNormalized: String,
    val receiverNormalized: String,
    val body: String,
    val timestampMs: Long,
    val peerNameRaw: String,
    val ownerName: String?,
    val ownerPhone: String?
)

/** Canonical message identity used to avoid importing the same SMS from multiple exports. */
data class SmsMessageDuplicateKey(
    val senderNormalized: String,
    val receiverNormalized: String,
    val timestampMs: Long,
    val body: String
)

data class SmsMessageDuplicateMetadata(
    val id: Long,
    val senderNormalized: String,
    val receiverNormalized: String,
    val timestampMs: Long
)

data class SmsMessageDuplicateBody(
    val id: Long,
    val body: String
)

@Dao
interface SmsArchiveDao {

    // Only the archive row invalidates this overview. The SQL below still calculates both
    // counts, but the import worker calls touchArchive exactly once at each terminal file
    // boundary. Message and archive-file write transactions therefore never re-run COUNT(*).
    @RawQuery(observedEntities = [SmsArchiveEntity::class])
    fun observeArchives(query: SupportSQLiteQuery): Flow<List<SmsArchiveOverview>>

    fun observeArchives(): Flow<List<SmsArchiveOverview>> = observeArchives(
        SimpleSQLiteQuery(
            """
                SELECT a.id, a.name, a.folderUri, a.createdAt, a.updatedAt, a.ownerName, a.ownerPhone, a.collectionName, a.collectionId, a.isPeriodContainer, a.archiveYear, a.archiveMonth, a.archiveNote,
                       (SELECT COUNT(*) FROM sms_archive_files f WHERE f.archiveId = a.id) AS fileCount,
                       (SELECT COUNT(*) FROM sms_messages m WHERE m.archiveId = a.id) AS messageCount
                FROM sms_archives a
                ORDER BY a.updatedAt DESC, a.id DESC
            """.trimIndent()
        )
    )

    @Query("SELECT * FROM sms_archives WHERE id = :archiveId LIMIT 1")
    suspend fun getArchive(archiveId: Long): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE id IN (:archiveIds)")
    suspend fun getArchivesByIds(archiveIds: List<Long>): List<SmsArchiveEntity>

    @Query("SELECT COUNT(*) FROM sms_archives WHERE archiveYear = :year AND id != :containerId")
    suspend fun countOtherArchivesInYear(year: Int, containerId: Long): Int

    @Query("SELECT COUNT(*) FROM sms_archive_files WHERE archiveId = :archiveId")
    suspend fun countFilesForArchive(archiveId: Long): Int

    @Query("SELECT COUNT(*) FROM sms_messages WHERE archiveId = :archiveId")
    suspend fun countMessagesForArchive(archiveId: Long): Int

    @Query("""
        SELECT DISTINCT a.archiveYear FROM sms_archives a
        WHERE a.archiveYear IS NOT NULL
          AND NOT (a.isPeriodContainer = 1 AND a.archiveMonth IS NULL)
          AND NOT EXISTS (
            SELECT 1 FROM sms_archives c
            WHERE c.isPeriodContainer = 1
              AND c.archiveYear = a.archiveYear
              AND c.archiveMonth IS NULL
          )
    """)
    suspend fun findYearsMissingYearContainer(): List<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertArchiveIfAbsent(archive: SmsArchiveEntity): Long

    /** Ensures legacy year-group markers exist without changing any restored archive identity. */
    @Transaction
    suspend fun ensureYearContainersForClassifiedArchives() {
        val now = System.currentTimeMillis()
        findYearsMissingYearContainer().forEach { year ->
            insertArchiveIfAbsent(
                SmsArchiveEntity(
                    name = "أرشيف عام $year",
                    createdAt = now,
                    updatedAt = now,
                    isPeriodContainer = true,
                    archiveYear = year,
                    archiveMonth = null
                )
            )
        }
    }

    /**
     * Reclassifies selected handset archives atomically. Month, owner, collection,
     * source-folder and child-row identities are intentionally untouched.
     */
    @Transaction
    suspend fun moveArchivesToYear(archiveIds: List<Long>, targetYear: Int): Int {
        require(targetYear in 1900..2200) { "السنة خارج النطاق المقبول." }
        val ids = archiveIds.distinct()
        require(ids.isNotEmpty()) { "حدد أرشيفاً واحداً على الأقل." }
        // Stay below SQLite's bind-parameter ceiling even when the user selects a very large archive set.
        val selected = ids.chunked(500).flatMap { getArchivesByIds(it) }.filterNot { it.isPeriodContainer }
        require(selected.size == ids.size) {
            "تغيرت قائمة الأرشيفات المحددة أو لم تعد بعض السجلات متاحة؛ لم يُنقل أي أرشيف."
        }
        require(selected.isNotEmpty()) { "لم يتم العثور على أرشيفات قابلة للنقل." }
        val now = System.currentTimeMillis()
        if (findPeriodContainer(targetYear, null) == null) {
            insertArchiveIfAbsent(
                SmsArchiveEntity(
                    name = "أرشيف عام $targetYear",
                    createdAt = now,
                    updatedAt = now,
                    isPeriodContainer = true,
                    archiveYear = targetYear,
                    archiveMonth = null
                )
            )
        }
        selected.forEach { archive ->
            updateArchivePeriod(
                archiveId = archive.id,
                year = targetYear,
                month = archive.archiveMonth,
                note = archive.archiveNote,
                isPeriodContainer = false,
                updatedAt = now
            )
        }
        selected.mapNotNull { it.archiveYear }.filter { it != targetYear }.distinct().forEach { oldYear ->
            val oldContainer = findPeriodContainer(oldYear, null) ?: return@forEach
            val hasArchives = countOtherArchivesInYear(oldYear, oldContainer.id) > 0
            val hasFiles = countFilesForArchive(oldContainer.id) > 0
            val hasMessages = countMessagesForArchive(oldContainer.id) > 0
            val hasPreservedMetadata = !oldContainer.folderUri.isNullOrBlank() ||
                !oldContainer.collectionName.isNullOrBlank() ||
                !oldContainer.collectionId.isNullOrBlank() ||
                !oldContainer.archiveNote.isNullOrBlank() ||
                !oldContainer.ownerName.isNullOrBlank() ||
                !oldContainer.ownerPhone.isNullOrBlank() ||
                oldContainer.ownerPhoneAliases.isNotBlank()
            if (!hasArchives && !hasFiles && !hasMessages && !hasPreservedMetadata) {
                deleteArchive(oldContainer.id)
            }
        }
        return selected.size
    }

    @Query("SELECT * FROM sms_archives WHERE isPeriodContainer = 1 AND archiveYear = :year AND ((archiveMonth IS NULL AND :month IS NULL) OR archiveMonth = :month) ORDER BY id DESC LIMIT 1")
    suspend fun findPeriodContainer(year: Int, month: Int?): SmsArchiveEntity?

    @Query("SELECT COUNT(*) FROM sms_archives WHERE archiveYear = :year AND (:month IS NULL OR archiveMonth = :month)")
    suspend fun countFolderRows(year: Int, month: Int?): Int

    @Query("SELECT COUNT(DISTINCT archiveMonth) FROM sms_archives WHERE archiveYear = :year AND archiveMonth IS NOT NULL")
    suspend fun countMonthFolders(year: Int): Int

    @Query("SELECT COUNT(*) FROM sms_archives WHERE archiveYear = :year AND (:month IS NULL OR archiveMonth = :month) AND isPeriodContainer = 0")
    suspend fun countFolderArchives(year: Int, month: Int?): Int

    @Query("""
        SELECT COUNT(*) FROM sms_messages m
        INNER JOIN sms_archives a ON a.id = m.archiveId
        WHERE a.archiveYear = :year AND (:month IS NULL OR a.archiveMonth = :month)
    """)
    suspend fun countFolderMessages(year: Int, month: Int?): Long

    @Transaction
    suspend fun getArchiveFolderDeletionSummary(year: Int, month: Int?): SmsArchiveFolderDeletionSummary {
        require(year in 1900..2200) { "السنة خارج النطاق المقبول." }
        require(month == null || month in 1..12) { "الشهر يجب أن يكون بين 1 و12." }
        val rows = countFolderRows(year, month)
        val folders = if (month == null) {
            (if (rows > 0) 1 else 0) + countMonthFolders(year)
        } else {
            if (rows > 0) 1 else 0
        }
        return SmsArchiveFolderDeletionSummary(
            year = year,
            month = month,
            folderCount = folders,
            archiveCount = countFolderArchives(year, month),
            messageCount = countFolderMessages(year, month)
        )
    }

    @Query("DELETE FROM sms_archives WHERE archiveYear = :year AND (:month IS NULL OR archiveMonth = :month)")
    suspend fun deleteArchiveFolderRows(year: Int, month: Int?)

    @Transaction
    suspend fun deleteArchiveFolderRecursively(year: Int, month: Int?): SmsArchiveFolderDeletionSummary {
        val summary = getArchiveFolderDeletionSummary(year, month)
        deleteArchiveFolderRows(year, month)
        return summary
    }

    @Query("""
        UPDATE sms_archives
        SET archiveYear = :targetYear, updatedAt = :updatedAt
        WHERE archiveYear = :sourceYear AND archiveMonth = :month AND isPeriodContainer = 0
    """)
    suspend fun moveMonthArchiveMembersToYear(sourceYear: Int, month: Int, targetYear: Int, updatedAt: Long): Int

    @Query("""
        UPDATE sms_archives
        SET archiveYear = NULL, archiveMonth = NULL, updatedAt = :updatedAt
        WHERE archiveYear = :sourceYear AND archiveMonth = :month AND isPeriodContainer = 0
    """)
    suspend fun moveMonthArchiveMembersToRoot(sourceYear: Int, month: Int, updatedAt: Long): Int

    @Transaction
    suspend fun moveArchiveMonthFolder(sourceYear: Int, month: Int, targetYear: Int?): Int {
        require(sourceYear in 1900..2200) { "السنة المصدر خارج النطاق المقبول." }
        require(month in 1..12) { "حدد مجلداً شهرياً صالحاً للنقل." }
        require(targetYear == null || targetYear in 1900..2200) { "السنة المستهدفة خارج النطاق المقبول." }
        require(targetYear != sourceYear) { "لا يمكن نقل المجلد إلى نفسه أو إلى أحد فروعه." }

        val now = System.currentTimeMillis()
        val sourceMarker = findPeriodContainer(sourceYear, month)
        val moved = if (targetYear == null) {
            moveMonthArchiveMembersToRoot(sourceYear, month, now)
        } else {
            if (findPeriodContainer(targetYear, null) == null) {
                insertArchiveIfAbsent(
                    SmsArchiveEntity(
                        name = "أرشيف عام $targetYear",
                        createdAt = now,
                        updatedAt = now,
                        isPeriodContainer = true,
                        archiveYear = targetYear,
                        archiveMonth = null
                    )
                )
            }
            moveMonthArchiveMembersToYear(sourceYear, month, targetYear, now)
        }

        if (targetYear == null) {
            sourceMarker?.let { deleteArchive(it.id) }
        } else {
            val destinationMarker = findPeriodContainer(targetYear, month)
            if (sourceMarker != null) {
                if (destinationMarker == null) {
                    updateArchivePeriod(
                        archiveId = sourceMarker.id,
                        year = targetYear,
                        month = month,
                        note = sourceMarker.archiveNote,
                        isPeriodContainer = true,
                        updatedAt = now
                    )
                } else {
                    deleteArchive(sourceMarker.id)
                }
            } else if (destinationMarker == null) {
                insertArchiveIfAbsent(
                    SmsArchiveEntity(
                        name = String.format(java.util.Locale.ROOT, "%02d - شهر %02d", month, month),
                        createdAt = now,
                        updatedAt = now,
                        isPeriodContainer = true,
                        archiveYear = targetYear,
                        archiveMonth = month
                    )
                )
            }
        }

        // Do not leave an empty year container after its final month was moved away.
        if (countFolderRows(sourceYear, null) <= 1) {
            findPeriodContainer(sourceYear, null)?.let { deleteArchive(it.id) }
        }
        return moved
    }

    @Query("UPDATE sms_archives SET archiveYear = :year, archiveMonth = :month, archiveNote = :note, isPeriodContainer = :isPeriodContainer, updatedAt = :updatedAt WHERE id = :archiveId")
    suspend fun updateArchivePeriod(archiveId: Long, year: Int?, month: Int?, note: String?, isPeriodContainer: Boolean, updatedAt: Long)

    @Query("SELECT * FROM sms_archives WHERE ownerPhone = :ownerPhone OR instr('|' || ownerPhoneAliases || '|', '|' || :ownerPhone || '|') > 0 ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByOwnerPhone(ownerPhone: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE archiveYear = :year AND ((archiveMonth IS NULL AND :month IS NULL) OR archiveMonth = :month) AND (ownerPhone = :ownerPhone OR instr('|' || ownerPhoneAliases || '|', '|' || :ownerPhone || '|') > 0) ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByOwnerPhoneAndPeriod(ownerPhone: String, year: Int, month: Int?): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE ownerName = :ownerName AND (ownerPhone IS NULL OR TRIM(ownerPhone) = '') ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByNameOnly(ownerName: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE ownerName = :ownerName ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByOwnerName(ownerName: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE ownerName = :ownerName AND archiveYear = :year AND ((archiveMonth IS NULL AND :month IS NULL) OR archiveMonth = :month) ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByOwnerNameAndPeriod(ownerName: String, year: Int, month: Int?): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE folderUri = :folderUri LIMIT 1")
    suspend fun findArchiveByFolderUri(folderUri: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE collectionId = :collectionId AND (ownerPhone = :ownerPhone OR instr('|' || ownerPhoneAliases || '|', '|' || :ownerPhone || '|') > 0) ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByCollectionIdAndOwnerPhone(collectionId: String, ownerPhone: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE collectionId = :collectionId AND ownerPhone IS NULL AND ownerName = :ownerName ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByCollectionIdAndOwnerName(collectionId: String, ownerName: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE collectionName = :collectionName AND (ownerPhone = :ownerPhone OR instr('|' || ownerPhoneAliases || '|', '|' || :ownerPhone || '|') > 0) ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByCollectionAndOwnerPhone(collectionName: String, ownerPhone: String): SmsArchiveEntity?

    @Query("SELECT * FROM sms_archives WHERE collectionName = :collectionName AND ownerPhone IS NULL AND ownerName = :ownerName ORDER BY updatedAt DESC, id DESC LIMIT 1")
    suspend fun findArchiveByCollectionAndOwnerName(collectionName: String, ownerName: String): SmsArchiveEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertArchive(archive: SmsArchiveEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restoreArchives(items: List<SmsArchiveEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restoreArchiveFiles(items: List<SmsArchiveFileEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun restoreMessages(items: List<SmsMessageEntity>)

    @Query("DELETE FROM sms_messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM sms_archive_files")
    suspend fun deleteAllArchiveFiles()

    @Query("DELETE FROM sms_archives")
    suspend fun deleteAllArchives()

    @Query("UPDATE sms_archives SET ownerName = :ownerName, ownerPhone = :ownerPhone, updatedAt = :updatedAt WHERE id = :archiveId")
    suspend fun updateArchiveOwnerIdentity(archiveId: Long, ownerName: String?, ownerPhone: String?, updatedAt: Long)

    @Query("UPDATE sms_archives SET ownerPhoneAliases = :aliases, updatedAt = :updatedAt WHERE id = :archiveId")
    suspend fun updateArchiveOwnerPhoneAliases(archiveId: Long, aliases: String, updatedAt: Long)

    @Query("UPDATE sms_archives SET collectionName = :collectionName, collectionId = :collectionId, updatedAt = :updatedAt WHERE id = :archiveId")
    suspend fun updateArchiveCollection(archiveId: Long, collectionName: String?, collectionId: String?, updatedAt: Long)

    @Query("UPDATE sms_archives SET name = :name, updatedAt = :updatedAt WHERE id = :archiveId")
    suspend fun renameArchive(archiveId: Long, name: String, updatedAt: Long)

    @Query("UPDATE sms_archives SET updatedAt = :updatedAt WHERE id = :archiveId")
    suspend fun touchArchive(archiveId: Long, updatedAt: Long)

    /** Invalidates archive overview observers once after bulk child-row restore without changing archive timestamps. */
    @Query("UPDATE sms_archives SET updatedAt = updatedAt WHERE id = (SELECT MIN(id) FROM sms_archives)")
    suspend fun invalidateArchiveOverview()

    @Query("DELETE FROM sms_archives WHERE id = :archiveId")
    suspend fun deleteArchive(archiveId: Long)

    @Query("SELECT * FROM sms_archive_files WHERE archiveId = :archiveId AND contentHash = :contentHash AND status = 'COMPLETED' LIMIT 1")
    suspend fun findCompletedFileByHash(archiveId: Long, contentHash: String): SmsArchiveFileEntity?

    @Query("""
        SELECT * FROM sms_archive_files
        WHERE archiveId = :archiveId
          AND contentHash IN (:contentHashes)
          AND status = 'COMPLETED'
    """)
    suspend fun findCompletedFilesByHashes(
        archiveId: Long,
        contentHashes: List<String>
    ): List<SmsArchiveFileEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertArchiveFiles(files: List<SmsArchiveFileEntity>): List<Long>

    @Query("SELECT * FROM sms_archive_files WHERE archiveId = :archiveId ORDER BY importedAt DESC, id DESC")
    fun observeFiles(archiveId: Long): Flow<List<SmsArchiveFileEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertArchiveFile(file: SmsArchiveFileEntity): Long

    @Query("""
        UPDATE sms_archive_files
        SET totalRows = :totalRows, importedRows = :importedRows,
            excludedRows = :excludedRows, invalidRows = :invalidRows, reviewRows = :reviewRows, status = :status
        WHERE id = :fileId
    """)
    suspend fun updateFileStats(
        fileId: Long,
        totalRows: Long,
        importedRows: Long,
        excludedRows: Long,
        invalidRows: Long,
        reviewRows: Long,
        status: String
    )

    @Query("UPDATE sms_archive_files SET rowReasonCountsJson = :rowReasonCountsJson WHERE id = :fileId")
    suspend fun updateFileRowReasonCounts(fileId: Long, rowReasonCountsJson: String)

    @RawQuery
    fun findDuplicateCandidatesCursor(query: SupportSQLiteQuery): Cursor

    @RawQuery
    fun findSourceRowCandidatesCursor(query: SupportSQLiteQuery): Cursor

    @Query("SELECT id, body FROM sms_messages WHERE id IN (:messageIds)")
    suspend fun loadDuplicateMessageBodies(messageIds: List<Long>): List<SmsMessageDuplicateBody>

    @Query("""
        SELECT senderNormalized, receiverNormalized, timestampMs, body
        FROM sms_messages
        WHERE archiveId = :archiveId
          AND timestampMs BETWEEN :minTs AND :maxTs
    """)
    suspend fun findExistingMessagesInTimestampRange(
        archiveId: Long,
        minTs: Long,
        maxTs: Long
    ): List<SmsMessageDuplicateKey>

    /** Source-row uniqueness remains a second safety net; cross-source duplicate detection is explicit. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMessages(messages: List<SmsMessageEntity>): List<Long>

    @Query("""
        WITH matching AS (
            SELECT
                CASE WHEN senderNormalized = :lookupPhone
                     THEN receiverNormalized ELSE senderNormalized END AS peerPhone,
                timestampMs, body, peerNameRaw, id
            FROM sms_messages
            WHERE archiveId = :archiveId
              AND (senderNormalized = :lookupPhone OR receiverNormalized = :lookupPhone)
        )
        SELECT m.peerPhone AS peerPhone,
               MAX(m.timestampMs) AS lastTimestamp,
               COUNT(*) AS messageCount,
               (SELECT latest.body FROM matching latest
                WHERE latest.peerPhone = m.peerPhone
                ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS lastMessageBody,
               (SELECT latest.peerNameRaw FROM matching latest
                WHERE latest.peerPhone = m.peerPhone AND latest.peerNameRaw != ''
                ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS peerName
        FROM matching m
        WHERE m.peerPhone != ''
        GROUP BY m.peerPhone
        ORDER BY lastTimestamp DESC, m.peerPhone
    """)
    suspend fun findConversations(archiveId: Long, lookupPhone: String): List<SmsConversationSummary>

    @Query("""
        WITH matching AS (
            SELECT archiveId, sourceFileId, timestampMs, body, id
            FROM sms_messages
            WHERE senderNormalized = :lookupPhone OR receiverNormalized = :lookupPhone
        )
        SELECT m.archiveId AS archiveId,
               a.name AS archiveName,
               m.sourceFileId AS sourceFileId,
               f.fileName AS sourceFileName,
               :lookupPhone AS peerPhone,
               MAX(m.timestampMs) AS lastTimestamp,
               COUNT(*) AS messageCount,
               (SELECT latest.body FROM matching latest
                WHERE latest.archiveId = m.archiveId
                  AND latest.sourceFileId = m.sourceFileId
                ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS lastMessageBody,
               NULL AS peerName,
               a.ownerName AS ownerName,
               a.ownerPhone AS ownerPhone
        FROM matching m
        INNER JOIN sms_archives a ON a.id = m.archiveId
        INNER JOIN sms_archive_files f ON f.id = m.sourceFileId
        GROUP BY m.archiveId, m.sourceFileId
        ORDER BY lastTimestamp DESC, a.name, f.fileName
    """)
    suspend fun findAssociationsAcrossArchives(lookupPhone: String): List<SmsArchiveAssociation>

    /**
     * Name-only handset exports retain a blank normalized owner endpoint. Search those
     * archives by their stored owner name and return the verified contact endpoint.
     */
    @Query("""
        WITH matching AS (
            SELECT m.archiveId, m.sourceFileId,
                   CASE
                       WHEN m.senderNormalized IS NULL OR m.senderNormalized = '' THEN m.receiverNormalized
                       ELSE m.senderNormalized
                   END AS peerPhone,
                   m.timestampMs, m.body, m.peerNameRaw, m.id
            FROM sms_messages m
            INNER JOIN sms_archives a ON a.id = m.archiveId
            WHERE a.ownerPhone IS NULL
              AND TRIM(COALESCE(NULLIF(a.ownerName, ''), a.name, '')) = TRIM(:ownerName) COLLATE NOCASE
              AND (
                  ((m.senderNormalized IS NULL OR m.senderNormalized = '') AND m.receiverNormalized IS NOT NULL AND m.receiverNormalized != '')
                  OR
                  ((m.receiverNormalized IS NULL OR m.receiverNormalized = '') AND m.senderNormalized IS NOT NULL AND m.senderNormalized != '')
              )
        )
        SELECT m.archiveId AS archiveId,
               a.name AS archiveName,
               m.sourceFileId AS sourceFileId,
               f.fileName AS sourceFileName,
               m.peerPhone AS peerPhone,
               MAX(m.timestampMs) AS lastTimestamp,
               COUNT(*) AS messageCount,
               (SELECT latest.body FROM matching latest
                WHERE latest.archiveId = m.archiveId
                  AND latest.sourceFileId = m.sourceFileId
                  AND latest.peerPhone = m.peerPhone
                ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS lastMessageBody,
               (SELECT latest.peerNameRaw FROM matching latest
                WHERE latest.archiveId = m.archiveId
                  AND latest.sourceFileId = m.sourceFileId
                  AND latest.peerPhone = m.peerPhone
                  AND latest.peerNameRaw IS NOT NULL AND latest.peerNameRaw != ''
                ORDER BY latest.timestampMs DESC, latest.id DESC LIMIT 1) AS peerName,
               COALESCE(NULLIF(a.ownerName, ''), a.name, '') AS ownerName,
               a.ownerPhone AS ownerPhone
        FROM matching m
        INNER JOIN sms_archives a ON a.id = m.archiveId
        INNER JOIN sms_archive_files f ON f.id = m.sourceFileId
        WHERE m.peerPhone IS NOT NULL AND m.peerPhone != ''
        GROUP BY m.archiveId, m.sourceFileId, m.peerPhone
        ORDER BY lastTimestamp DESC, a.name, f.fileName
    """)
    suspend fun findNameOnlyAssociationsAcrossArchives(ownerName: String): List<SmsArchiveAssociation>

    @Query("""
        SELECT * FROM sms_messages
        WHERE archiveId = :archiveId AND sourceFileId = :sourceFileId
          AND (senderNormalized = :lookupPhone OR receiverNormalized = :lookupPhone)
        ORDER BY timestampMs ASC, id ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getAssociationConversationMessages(
        archiveId: Long, sourceFileId: Long, lookupPhone: String,
        limit: Int = 500, offset: Int = 0
    ): List<SmsMessageEntity>

    @Query("""
        SELECT * FROM sms_messages
        WHERE archiveId = :archiveId
          AND (
              (senderNormalized = :lookupPhone AND receiverNormalized = :peerPhone)
              OR (senderNormalized = :peerPhone AND receiverNormalized = :lookupPhone)
          )
        ORDER BY timestampMs ASC, id ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getConversationMessages(
        archiveId: Long,
        lookupPhone: String,
        peerPhone: String,
        limit: Int = 500,
        offset: Int = 0
    ): List<SmsMessageEntity>

    /** Literal substring/phrase search across all stored SMS archives. Results are newest first. */
    @Query("""
        SELECT m.id AS messageId, m.archiveId AS archiveId, a.name AS archiveName,
               m.sourceFileId AS sourceFileId, f.fileName AS sourceFileName,
               m.senderRaw AS senderRaw, m.receiverRaw AS receiverRaw,
               m.senderNormalized AS senderNormalized, m.receiverNormalized AS receiverNormalized,
               m.body AS body, m.timestampMs AS timestampMs,
               COALESCE(m.peerNameRaw, '') AS peerNameRaw
        FROM sms_messages m
        INNER JOIN sms_archives a ON a.id = m.archiveId
        INNER JOIN sms_archive_files f ON f.id = m.sourceFileId
        WHERE instr(lower(m.body), lower(:query)) > 0
        ORDER BY m.timestampMs DESC, m.id DESC
        LIMIT :limit
    """)
    suspend fun searchMessagesAcrossArchives(query: String, limit: Int): List<SmsMessageSearchHit>

    /** Conversation associated with a text-search hit, in chronological order. */
    @Query("""
        SELECT * FROM sms_messages
        WHERE archiveId = :archiveId AND (
            (senderNormalized = :senderPhone AND receiverNormalized = :receiverPhone)
            OR (senderNormalized = :receiverPhone AND receiverNormalized = :senderPhone)
        )
          AND (:startTimestampMs IS NULL OR timestampMs >= :startTimestampMs)
          AND (:endTimestampMs IS NULL OR timestampMs <= :endTimestampMs)
        ORDER BY timestampMs ASC, id ASC
        LIMIT :limit OFFSET :offset
    """)
    suspend fun getMessagePairConversationMessages(
        archiveId: Long,
        senderPhone: String,
        receiverPhone: String,
        startTimestampMs: Long?,
        endTimestampMs: Long?,
        limit: Int,
        offset: Int
    ): List<SmsMessageEntity>

    // Backup APIs intentionally expose bounded pages and preserve exact row identities.
    @Query("SELECT * FROM sms_archives WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun exportArchivesAfter(afterId: Long, limit: Int): List<SmsArchiveEntity>

    @Query("SELECT * FROM sms_archive_files WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun exportFilesAfter(afterId: Long, limit: Int): List<SmsArchiveFileEntity>

    @Query("SELECT * FROM sms_messages WHERE id > :afterId ORDER BY id LIMIT :limit")
    suspend fun exportMessagesAfter(afterId: Long, limit: Int): List<SmsMessageEntity>

    @RawQuery
    suspend fun findPhoneReferenceCandidates(query: SupportSQLiteQuery): List<SmsPhoneReferenceCandidate>

    @RawQuery
    suspend fun getPhoneReferenceMessageCandidates(query: SupportSQLiteQuery): List<SmsMessageEntity>

    @Query("SELECT COUNT(*) FROM sms_archives")
    suspend fun countArchives(): Long

    @Query("SELECT COUNT(*) FROM sms_archive_files")
    suspend fun countArchiveFiles(): Long

    @Query("SELECT COUNT(*) FROM sms_messages")
    fun observeAllMessageCount(): Flow<Long>

    @Query("SELECT COUNT(*) FROM sms_messages")
    suspend fun countAllMessages(): Long

    @Query("""
        SELECT COUNT(*) FROM sms_messages
        WHERE archiveId = :archiveId
          AND (senderNormalized = :lookupPhone OR receiverNormalized = :lookupPhone)
    """)
    suspend fun countMessagesForPhone(archiveId: Long, lookupPhone: String): Long

    @Query("SELECT COUNT(*) FROM sms_messages WHERE sourceFileId = :sourceFileId")
    suspend fun countMessagesForSourceFile(sourceFileId: Long): Long

    @Query("DELETE FROM sms_messages WHERE sourceFileId = :sourceFileId")
    suspend fun deleteMessagesForSourceFile(sourceFileId: Long)

    @Query("SELECT COUNT(*) FROM sms_messages WHERE archiveId = :archiveId")
    suspend fun countArchiveMessages(archiveId: Long): Long
}

/**
 * Fast, schema-preserving identity for duplicate detection. With a known archive owner,
 * it is represented as peer + direction; otherwise the ordered endpoint pair is retained
 * so a reversed conversation is never collapsed accidentally.
 */
internal data class SmsContentIdentity(
    val peerPhoneNormalized: String,
    val direction: String,
    val timestampMs: Long,
    val bodyNormalized: String
)

data class SmsBatchInsertResult(
    val inserted: Int,
    val duplicateInBatch: Int,
    val duplicateInArchive: Int,
    val ignoredSourceRowConflicts: Int
)

internal fun normalizeSmsBodyForDuplicate(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
        .replace("\u0000", "")
        .trim()
        .replace(DUPLICATE_BODY_WHITESPACE_REGEX, " ")
        .lowercase(Locale.ROOT)

internal fun smsContentIdentity(
    sender: String,
    receiver: String,
    timestampMs: Long,
    body: String,
    ownerPhone: String?
): SmsContentIdentity {
    val owner = ownerPhone.orEmpty().trim()
    val senderValue = sender.trim()
    val receiverValue = receiver.trim()
    val peerAndDirection = when {
        owner.isNotBlank() && senderValue == owner ->
            receiverValue to "OUT"
        owner.isNotBlank() && receiverValue == owner ->
            senderValue to "IN"
        else ->
            "${senderValue}\u001f${receiverValue}" to "PAIR"
    }
    return SmsContentIdentity(
        peerPhoneNormalized = peerAndDirection.first,
        direction = peerAndDirection.second,
        timestampMs = timestampMs,
        bodyNormalized = normalizeSmsBodyForDuplicate(body)
    )
}

internal fun SmsMessageEntity.contentIdentity(ownerPhone: String?): SmsContentIdentity =
    smsContentIdentity(senderNormalized, receiverNormalized, timestampMs, body, ownerPhone)

/**
 * Compatibility path for repository/backup importers. It intentionally uses the same
 * bounded timestamp query and in-memory identity comparison, never a per-row OR predicate.
 */
suspend fun SmsArchiveDao.insertMessagesDeduplicated(
    messages: List<SmsMessageEntity>
): List<Long> {
    if (messages.isEmpty()) return emptyList()
    val archiveId = messages.first().archiveId
    require(messages.all { it.archiveId == archiveId }) {
        "لا يجوز خلط رسائل أرشيفات مختلفة."
    }
    val ownerPhone = getArchive(archiveId)?.ownerPhone
    val candidates = LinkedHashMap<SmsContentIdentity, SmsMessageEntity>()
    messages.forEach { message ->
        val key = message.contentIdentity(ownerPhone)
        if (!candidates.containsKey(key)) candidates[key] = message
    }
    if (candidates.isEmpty()) return emptyList()
    val minTimestamp = candidates.values.minOf { it.timestampMs }
    val maxTimestamp = candidates.values.maxOf { it.timestampMs }
    val existing = findExistingMessagesInTimestampRange(archiveId, minTimestamp, maxTimestamp)
        .map { smsContentIdentity(it.senderNormalized, it.receiverNormalized, it.timestampMs, it.body, ownerPhone) }
        .toHashSet()
    val newMessages = candidates.filterKeys { it !in existing }.values.toList()
    return if (newMessages.isEmpty()) emptyList() else insertMessages(newMessages)
}

/**
 * Inserts one bounded worker batch in a single Room/SQLite transaction. The table and
 * indexes are unchanged; the existing source-row unique index remains the final safety net.
 */
internal suspend fun SmsArchiveDao.insertMessagesDeduplicatedFast(
    database: RoomDatabase,
    messages: List<SmsMessageEntity>,
    ownerPhone: String? = null,
    detectSourceRowReplay: Boolean = true
): SmsBatchInsertResult {
    if (messages.isEmpty()) return SmsBatchInsertResult(0, 0, 0, 0)
    val archiveId = messages.first().archiveId
    require(messages.all { it.archiveId == archiveId }) {
        "لا يجوز خلط رسائل أرشيفات مختلفة."
    }
    return database.withTransaction {
        val candidates = LinkedHashMap<SmsContentIdentity, SmsMessageEntity>()
        var duplicateInBatch = 0
        messages.forEach { message ->
            val key = message.contentIdentity(ownerPhone)
            if (candidates.containsKey(key)) duplicateInBatch++ else candidates[key] = message
        }
        if (candidates.isEmpty()) {
            return@withTransaction SmsBatchInsertResult(0, duplicateInBatch, 0, 0)
        }

        // Query only endpoint/timestamp tuples present in this bounded input batch.
        // The composite Room indexes narrow each lookup to matching conversations; unlike
        // the former session index this never loads all SMS metadata for a 20M-row archive.
        // First recognize exact physical-row replays from a prior WorkManager attempt.
        // The source-row unique index keeps this lookup bounded to at most one row per candidate.
        val replayedIdentities = HashSet<SmsContentIdentity>()
        val identityByMessage = IdentityHashMap<SmsMessageEntity, SmsContentIdentity>(candidates.size)
        candidates.forEach { (identity, message) -> identityByMessage[message] = identity }
        if (detectSourceRowReplay) {
            // A source-file ID restored from the journal may already own committed rows after
            // interruption. Fresh source IDs were inserted by this Worker run and cannot have
            // message rows yet, so skip these indexed replay queries on that first attempt only.
            candidates.values.chunked(DUPLICATE_LOOKUP_CHUNK_SIZE).forEach { chunk ->
                val candidatesBySourceRow = chunk.associate { message ->
                    Triple(message.sourceFileId, message.sheetName, message.rowNumber) to identityByMessage.getValue(message)
                }
                val args = ArrayList<Any>(chunk.size * 3)
                val predicates = chunk.joinToString(" OR ") {
                    args += it.sourceFileId
                    args += it.sheetName
                    args += it.rowNumber
                    "(sourceFileId = ? AND sheetName = ? AND rowNumber = ?)"
                }
                val query = SimpleSQLiteQuery(
                    """
                    SELECT sourceFileId, sheetName, rowNumber,
                           senderNormalized, receiverNormalized, timestampMs, body
                    FROM sms_messages
                    WHERE $predicates
                    """.trimIndent(),
                    args.toTypedArray()
                )
                findSourceRowCandidatesCursor(query).use { cursor ->
                    while (cursor.moveToNext()) {
                        val sourceKey = Triple(cursor.getLong(0), cursor.getString(1), cursor.getLong(2))
                        val candidateIdentity = candidatesBySourceRow[sourceKey] ?: continue
                        val identity = smsContentIdentity(
                            cursor.getString(3),
                            cursor.getString(4),
                            cursor.getLong(5),
                            cursor.getString(6),
                            ownerPhone
                        )
                        if (identity == candidateIdentity) {
                            replayedIdentities += candidateIdentity
                        }
                    }
                }
            }
        }

        // Replaying the same physical source row after a Worker retry is not a
        // new archive-level duplicate. It is ignored as an already committed row.
        var duplicateInArchive = 0
        val remainingCandidates = candidates.values.filter {
            identityByMessage.getValue(it) !in replayedIdentities
        }
        val notYetStored = remainingCandidates.chunked(DUPLICATE_LOOKUP_CHUNK_SIZE).flatMap { chunk ->
            val candidatesByIdentity = chunk.associateBy { identityByMessage.getValue(it) }
            val args = ArrayList<Any>(1 + chunk.size * 3)
            args += archiveId
            val predicates = chunk.joinToString(" OR ") {
                args += it.senderNormalized
                args += it.receiverNormalized
                args += it.timestampMs
                "(senderNormalized = ? AND receiverNormalized = ? AND timestampMs = ?)"
            }
            val query = SimpleSQLiteQuery(
                """
                SELECT senderNormalized, receiverNormalized, timestampMs, body
                FROM sms_messages
                WHERE archiveId = ? AND ($predicates)
                """.trimIndent(),
                args.toTypedArray()
            )
            val existingIdentities = HashSet<SmsContentIdentity>()
            findDuplicateCandidatesCursor(query).use { cursor ->
                while (cursor.moveToNext()) {
                    val identity = smsContentIdentity(
                        cursor.getString(0),
                        cursor.getString(1),
                        cursor.getLong(2),
                        cursor.getString(3),
                        ownerPhone
                    )
                    if (identity in candidatesByIdentity) {
                        existingIdentities += identity
                        if (existingIdentities.size == candidatesByIdentity.size) break
                    }
                }
            }
            duplicateInArchive += existingIdentities.size
            chunk.filter { identityByMessage.getValue(it) !in existingIdentities }
        }
        if (notYetStored.isEmpty()) {
            return@withTransaction SmsBatchInsertResult(0, duplicateInBatch, duplicateInArchive, 0)
        }

        val statement = database.openHelper.writableDatabase.compileStatement(
            """
            INSERT OR IGNORE INTO sms_messages (
                archiveId, sourceFileId, sheetName, rowNumber,
                senderRaw, receiverRaw, senderNormalized, receiverNormalized,
                body, timestampMs, importDecision, decisionReason, importedAt,
                peerNameRaw, messageIdRaw, serviceCenterRaw, senderNameRaw, receiverNameRaw
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent()
        )
        var inserted = 0
        var ignoredSourceRowConflicts = 0
        try {
            notYetStored.forEach { message ->
                statement.clearBindings()
                statement.bindLong(1, message.archiveId)
                statement.bindLong(2, message.sourceFileId)
                statement.bindString(3, message.sheetName)
                statement.bindLong(4, message.rowNumber)
                statement.bindString(5, message.senderRaw)
                statement.bindString(6, message.receiverRaw)
                statement.bindString(7, message.senderNormalized)
                statement.bindString(8, message.receiverNormalized)
                statement.bindString(9, message.body)
                statement.bindLong(10, message.timestampMs)
                statement.bindString(11, message.importDecision)
                statement.bindString(12, message.decisionReason)
                statement.bindLong(13, message.importedAt)
                statement.bindString(14, message.peerNameRaw)
                statement.bindString(15, message.messageIdRaw)
                statement.bindString(16, message.serviceCenterRaw)
                statement.bindString(17, message.senderNameRaw)
                statement.bindString(18, message.receiverNameRaw)
                val insertedId = statement.executeInsert()
                if (insertedId == -1L) {
                    ignoredSourceRowConflicts++
                } else {
                    inserted++
                }
            }
        } finally {
            statement.close()
        }
        SmsBatchInsertResult(inserted, duplicateInBatch, duplicateInArchive, ignoredSourceRowConflicts)
    }
}

/**
 * Three bind variables per candidate plus archiveId for the archive query: 300 rows use
 * 901 parameters, below SQLite's legacy 999-variable ceiling while reducing query round-trips.
 */
private const val DUPLICATE_LOOKUP_CHUNK_SIZE = 300
private val DUPLICATE_BODY_WHITESPACE_REGEX = Regex("""\s+""")
/**
 * Session-scoped archive duplicate index.
 *
 * The in-memory structure stores only the 64-bit short-key fingerprint plus row ID,
 * timestamp and endpoint columns. Full SMS bodies are fetched from SQLCipher only when
 * a candidate shares the fingerprint AND its exact peer/direction/timestamp short key.
 */
internal class SmsArchiveDuplicateIndex(
    val archiveId: Long,
    private val ownerPhone: String?,
    existing: List<SmsMessageDuplicateMetadata>
) {
    private val rowsByFingerprint = HashMap<Long, MutableList<SmsMessageDuplicateMetadata>>(existing.size * 2)

    init {
        rebuild(existing)
    }

    fun rebuild(existing: List<SmsMessageDuplicateMetadata>) {
        rowsByFingerprint.clear()
        existing.forEach(::addMetadata)
    }

    /** Returns IDs only for rows whose fingerprint bucket and abbreviated identity both match. */
    fun candidateMessageIds(identities: Collection<SmsContentIdentity>): List<Long> {
        if (identities.isEmpty()) return emptyList()
        val shortKeys = identities.map { it.shortKey() }.toHashSet()
        val fingerprints = shortKeys.map(::fingerprint).toHashSet()
        return fingerprints.flatMap { value ->
            rowsByFingerprint[value].orEmpty()
                .asSequence()
                .filter { it.toShortKey().let(shortKeys::contains) }
                .map { it.id }
                .toList()
        }
    }

    /** Full body strings are consulted only for matching short-key candidates. */
    fun contains(identity: SmsContentIdentity, existingBodiesById: Map<Long, String>): Boolean {
        val shortKey = identity.shortKey()
        val bucket = rowsByFingerprint[fingerprint(shortKey)].orEmpty()
        return bucket.any { row ->
            if (row.toShortKey() != shortKey) {
                false
            } else {
                val body = existingBodiesById[row.id] ?: return@any false
                normalizeSmsBodyForDuplicate(body) == identity.bodyNormalized
            }
        }
    }

    fun add(messageId: Long, message: SmsMessageEntity) {
        val metadata = SmsMessageDuplicateMetadata(
            id = messageId,
            senderNormalized = message.senderNormalized,
            receiverNormalized = message.receiverNormalized,
            timestampMs = message.timestampMs
        )
        addMetadata(metadata)
    }

    private fun addMetadata(metadata: SmsMessageDuplicateMetadata) {
        val shortKey = metadata.toShortKey()
        rowsByFingerprint.getOrPut(fingerprint(shortKey)) { ArrayList() }.add(metadata)
    }

    private data class ShortKey(
        val peerPhoneNormalized: String,
        val direction: String,
        val timestampMs: Long
    )

    private fun SmsContentIdentity.shortKey() = ShortKey(
        peerPhoneNormalized = peerPhoneNormalized,
        direction = direction,
        timestampMs = timestampMs
    )

    private fun SmsMessageDuplicateMetadata.toShortKey(): ShortKey {
        val canonical = smsContentIdentity(
            sender = senderNormalized,
            receiver = receiverNormalized,
            timestampMs = timestampMs,
            body = "",
            ownerPhone = ownerPhone
        )
        return canonical.shortKey()
    }

    private fun fingerprint(key: ShortKey): Long {
        // FNV-1a 64-bit over short identity columns only; exact equality handles hash collisions.
        var hash = -0x340d631b7bdddcdbL
        fun mix(value: String) {
            value.forEach { char -> hash = (hash xor char.code.toLong()) * 0x100000001b3L }
            hash = (hash xor 0xffL) * 0x100000001b3L
        }
        mix(key.peerPhoneNormalized)
        mix(key.direction)
        mix(key.timestampMs.toString())
        return hash
    }
}
