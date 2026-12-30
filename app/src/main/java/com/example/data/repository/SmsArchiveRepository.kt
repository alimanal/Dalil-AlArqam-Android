package com.example.data.repository

import com.example.data.db.dao.SmsArchiveDao
import com.example.data.db.dao.insertMessagesDeduplicated
import com.example.data.db.dao.SmsArchiveOverview
import com.example.data.db.dao.SmsConversationSummary
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.data.db.dao.SmsMessageSearchHit
import com.example.data.db.dao.SmsArchiveFolderDeletionSummary
import com.example.data.db.dao.SmsPhoneReferenceCandidate
import com.example.data.db.entity.SmsArchiveEntity
import com.example.data.db.entity.SmsArchiveFileEntity
import com.example.data.db.entity.SmsMessageEntity
import com.example.data.db.dao.InternalDirectoryDao
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.sms.SmsPhoneLookupTokens
import com.example.domain.sms.SmsPhoneReferenceMatcher
import com.example.data.db.dao.SmsPhoneReferenceSql
import com.example.domain.sms.SmsArchiveFilenameParser
import kotlinx.coroutines.flow.Flow

class SmsArchiveRepository(
    private val smsDao: SmsArchiveDao,
    private val directoryDao: InternalDirectoryDao
) {
    fun observeArchives(): Flow<List<SmsArchiveOverview>> = smsDao.observeArchives()

    fun observeTotalMessageCount(): Flow<Long> = smsDao.observeAllMessageCount()

    fun observeFiles(archiveId: Long) = smsDao.observeFiles(archiveId)

    private fun validateArchivePeriod(year: Int?, month: Int?) {
        require(year == null || year in 1900..2200) { "السنة خارج النطاق المقبول." }
        require(month == null || month in 1..12) { "الشهر يجب أن يكون بين 1 و12." }
        require(month == null || year != null) { "لا يمكن تحديد شهر دون سنة." }
    }

    /** Creates an empty, durable path marker so a month remains visible before the first handset import. */
    suspend fun createArchivePath(year: Int, month: Int?, note: String?): Long {
        validateArchivePeriod(year, month)
        val existing = smsDao.findPeriodContainer(year, month)
        if (existing != null) {
            smsDao.updateArchivePeriod(existing.id, year, month, note?.trim()?.takeIf(String::isNotBlank), true, System.currentTimeMillis())
            return existing.id
        }
        val monthLabel = month?.let { String.format(java.util.Locale.ROOT, "%02d", it) + " - " + SMS_MONTH_NAMES[it - 1] }
        val pathName = if (monthLabel == null) "أرشيف عام $year" else "أرشيف $monthLabel $year"
        return createArchive(
            name = pathName,
            archiveYear = year,
            archiveMonth = month,
            archiveNote = note,
            isPeriodContainer = true
        )
    }

    suspend fun updateArchivePeriod(archiveId: Long, year: Int?, month: Int?) {
        validateArchivePeriod(year, month)
        require(smsDao.getArchive(archiveId) != null) { "الأرشيف المحدد غير موجود." }
        smsDao.updateArchivePeriod(archiveId, year, month, null, false, System.currentTimeMillis())
    }

    /** Moves existing handset archives to a year without touching their month or child rows. */
    suspend fun moveArchivesToYear(archiveIds: List<Long>, targetYear: Int): Int {
        validateArchivePeriod(targetYear, null)
        return smsDao.moveArchivesToYear(archiveIds, targetYear)
    }

    suspend fun getArchiveFolderDeletionSummary(year: Int, month: Int?): SmsArchiveFolderDeletionSummary {
        validateArchivePeriod(year, month)
        return smsDao.getArchiveFolderDeletionSummary(year, month)
    }

    suspend fun renameArchiveFolder(year: Int, month: Int?, rawName: String) {
        validateArchivePeriod(year, month)
        val name = rawName.trim()
        require(name.isNotEmpty()) { "اسم المجلد مطلوب." }
        var marker = smsDao.findPeriodContainer(year, month)
        if (marker == null) {
            createArchivePath(year, month, null)
            marker = smsDao.findPeriodContainer(year, month)
        }
        requireNotNull(marker) { "تعذر العثور على مجلد الأرشيف." }
        smsDao.renameArchive(marker.id, name, System.currentTimeMillis())
    }

    suspend fun moveArchiveMonthFolder(sourceYear: Int, month: Int, targetYear: Int?): Int {
        validateArchivePeriod(sourceYear, month)
        require(targetYear == null || targetYear in 1900..2200) { "السنة المستهدفة خارج النطاق المقبول." }
        require(targetYear != sourceYear) { "لا يمكن نقل المجلد إلى نفسه أو إلى أحد فروعه." }
        return smsDao.moveArchiveMonthFolder(sourceYear, month, targetYear)
    }

    suspend fun deleteArchiveFolderRecursively(year: Int, month: Int?): SmsArchiveFolderDeletionSummary {
        validateArchivePeriod(year, month)
        return smsDao.deleteArchiveFolderRecursively(year, month)
    }

    companion object {
        val SMS_MONTH_NAMES = listOf("يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو", "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر")
    }

    suspend fun createArchive(name: String, folderUri: String? = null, collectionName: String? = null, collectionId: String? = null, ownerName: String? = null, ownerPhone: String? = null, ownerPhoneAliases: List<String> = emptyList(), archiveYear: Int? = null, archiveMonth: Int? = null, archiveNote: String? = null, isPeriodContainer: Boolean = false): Long {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "اسم الأرشيف مطلوب." }
        validateArchivePeriod(archiveYear, archiveMonth)
        if (!folderUri.isNullOrBlank()) {
            smsDao.findArchiveByFolderUri(folderUri)?.let { return it.id }
        }
        val now = System.currentTimeMillis()
        return smsDao.insertArchive(
            SmsArchiveEntity(
                name = cleanName,
                folderUri = folderUri,
                collectionName = collectionName?.trim()?.takeIf(String::isNotBlank),
                collectionId = collectionId?.trim()?.takeIf(String::isNotBlank),
                ownerName = ownerName?.trim()?.takeIf(String::isNotBlank),
                ownerPhone = ownerPhone?.trim()?.takeIf(String::isNotBlank),
                ownerPhoneAliases = encodeOwnerPhoneAliases(ownerPhone, ownerPhoneAliases),
                archiveYear = archiveYear,
                archiveMonth = archiveMonth,
                archiveNote = archiveNote?.trim()?.takeIf(String::isNotBlank),
                isPeriodContainer = isPeriodContainer,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    private fun encodeOwnerPhoneAliases(primaryPhone: String?, aliases: List<String>): String {
        val values = (listOfNotNull(primaryPhone) + aliases.flatMap { it.split('|') })
            .mapNotNull { raw -> PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone }
            .distinct()
        return if (values.isEmpty()) "" else values.joinToString("|", prefix = "|", postfix = "|")
    }

    suspend fun getArchive(archiveId: Long): SmsArchiveEntity? = smsDao.getArchive(archiveId)
    /** Finds an existing handset archive regardless of its current collection. */
    suspend fun findExistingArchiveForOwner(ownerName: String?, ownerPhone: String?, ownerPhoneAliases: List<String> = emptyList()): SmsArchiveEntity? {
        val suppliedPhones = (listOfNotNull(ownerPhone) + ownerPhoneAliases).map { it.trim() }.filter(String::isNotBlank)
        val normalizedPhones = suppliedPhones.mapNotNull { raw ->
            PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone
        }.distinct()
        normalizedPhones.forEach { phone -> smsDao.findArchiveByOwnerPhone(phone)?.let { return it } }
        val cleanName = ownerName?.trim()?.takeIf(String::isNotBlank) ?: return null
        return smsDao.findArchiveByOwnerName(cleanName)
    }

    /** Reuses one handset archive only inside the selected year/month, keeping different months distinct. */
    suspend fun findExistingArchiveForOwnerInPeriod(
        ownerName: String?,
        ownerPhone: String?,
        ownerPhoneAliases: List<String> = emptyList(),
        year: Int,
        month: Int?
    ): SmsArchiveEntity? {
        validateArchivePeriod(year, month)
        val suppliedPhones = (listOfNotNull(ownerPhone) + ownerPhoneAliases).map { it.trim() }.filter(String::isNotBlank)
        val normalizedPhones = suppliedPhones.mapNotNull { raw ->
            PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone
        }.distinct()
        normalizedPhones.forEach { phone ->
            smsDao.findArchiveByOwnerPhoneAndPeriod(phone, year, month)?.let { return it }
        }
        val cleanName = ownerName?.trim()?.takeIf(String::isNotBlank) ?: return null
        return smsDao.findArchiveByOwnerNameAndPeriod(cleanName, year, month)
    }


    /**
     * Reuses an archive by verified phone, or by exact owner name when no phone is
     * available. A filename-only dump gets its own archive so unknown handsets are
     * never silently merged.
     */
    /**
     * Reuses by verified phone. Without a phone, reuse is limited to the same physical
     * personal-folder key; a matching display name alone is not identity.
     */
    /**
     * Reuses by verified phone. Without a phone, a resolved physical folder key is preferred.
     * Exact-name reuse is reserved for imports without a known folder path.
     */
    suspend fun getOrCreateArchiveForCollection(
        collectionName: String,
        ownerName: String?,
        ownerPhone: String?,
        fallbackDisplayName: String,
        collectionId: String? = null,
        ownerPhoneAliases: List<String> = emptyList(),
        ownerFolderKey: String? = null,
        primaryPhoneFromFile: Boolean = false,
        allowNameOnlyReuse: Boolean = true,
        archiveYear: Int? = null,
        archiveMonth: Int? = null
    ): Long {
        val cleanCollection = collectionName.trim()
        require(cleanCollection.isNotEmpty()) { "اسم مسار الأرشفة مطلوب." }
        validateArchivePeriod(archiveYear, archiveMonth)

        val suppliedPhone = ownerPhone?.trim().orEmpty()
        val normalized = suppliedPhone.takeIf(String::isNotBlank)?.let { PhoneNormalizer.normalize(it, "YE") }
        require(normalized == null || normalized.isValid) {
            "رقم الهاتف المدخل غير صالح؛ صححه أو اتركه فارغاً للربط بهوية المجلد فقط."
        }
        val cleanPhone = normalized?.normalizedPhone?.takeIf(String::isNotBlank)
        val cleanName = ownerName?.trim()?.takeIf(String::isNotBlank)
        val cleanFallbackName = fallbackDisplayName.trim().ifBlank { "تفريغ رسائل SMS" }
        val allOwnerPhones = (listOfNotNull(cleanPhone) + ownerPhoneAliases)
            .mapNotNull { raw -> PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone }
            .distinct()
        val matchPhones = if (primaryPhoneFromFile && cleanPhone != null) listOf(cleanPhone) else allOwnerPhones
        val existingByPhone = matchPhones.firstNotNullOfOrNull { phone ->
            if (!collectionId.isNullOrBlank()) {
                smsDao.findArchiveByCollectionIdAndOwnerPhone(collectionId, phone)
            } else {
                smsDao.findArchiveByCollectionAndOwnerPhone(cleanCollection, phone)
            }
        }
        val existingByFolder = if (matchPhones.isEmpty()) {
            ownerFolderKey?.trim()?.takeIf(String::isNotBlank)?.let { key -> smsDao.findArchiveByFolderUri(key) }
        } else null
        val existingByName = if (matchPhones.isEmpty() && ownerFolderKey.isNullOrBlank() && allowNameOnlyReuse) {
            cleanName?.let { name ->
                if (!collectionId.isNullOrBlank()) {
                    smsDao.findArchiveByCollectionIdAndOwnerName(collectionId, name)
                } else {
                    smsDao.findArchiveByCollectionAndOwnerName(cleanCollection, name)
                }
            }
        } else null
        val existing = existingByPhone ?: existingByFolder ?: existingByName
        if (existing != null) {
            val aliases = encodeOwnerPhoneAliases(existing.ownerPhone, listOf(existing.ownerPhoneAliases) + allOwnerPhones)
            if (aliases != existing.ownerPhoneAliases) {
                smsDao.updateArchiveOwnerPhoneAliases(existing.id, aliases, System.currentTimeMillis())
            }
            if (archiveYear != null || existing.archiveYear == null) {
                smsDao.updateArchivePeriod(existing.id, archiveYear, archiveMonth, existing.archiveNote, false, System.currentTimeMillis())
            }
            if ((existing.ownerName.isNullOrBlank() && cleanName != null) ||
                (existing.ownerPhone.isNullOrBlank() && cleanPhone != null)
            ) {
                smsDao.updateArchiveOwnerIdentity(
                    existing.id,
                    cleanName ?: existing.ownerName,
                    cleanPhone ?: existing.ownerPhone,
                    System.currentTimeMillis()
                )
            }
            return existing.id
        }

        val now = System.currentTimeMillis()
        val displayName = SmsArchiveFilenameParser.archiveDisplayName(cleanName, cleanPhone)
            .takeUnless { cleanName == null && cleanPhone == null }
            ?: cleanFallbackName
        return smsDao.insertArchive(
            SmsArchiveEntity(
                name = displayName,
                ownerName = cleanName,
                ownerPhone = cleanPhone,
                createdAt = now,
                updatedAt = now,
                collectionName = cleanCollection,
                collectionId = collectionId?.trim()?.takeIf(String::isNotBlank),
                ownerPhoneAliases = encodeOwnerPhoneAliases(cleanPhone, allOwnerPhones),
                folderUri = ownerFolderKey?.takeIf { matchPhones.isEmpty() },
                archiveYear = archiveYear,
                archiveMonth = archiveMonth
            )
        )
    }

    suspend fun updateArchiveOwnerIdentity(archiveId: Long, ownerName: String?, ownerPhone: String?) {
        require(smsDao.getArchive(archiveId) != null) { "الأرشيف المحدد غير موجود." }
        val suppliedPhone = ownerPhone?.trim().orEmpty()
        val normalizedPhone = suppliedPhone.takeIf(String::isNotBlank)?.let {
            PhoneNormalizer.normalize(it, "YE")
        }
        require(normalizedPhone == null || normalizedPhone.isValid) {
            "رقم صاحب الأرشيف غير صالح؛ صححه أو اتركه فارغاً."
        }
        smsDao.updateArchiveOwnerIdentity(
            archiveId,
            ownerName?.trim()?.takeIf(String::isNotBlank),
            normalizedPhone?.normalizedPhone?.takeIf(String::isNotBlank),
            System.currentTimeMillis()
        )
    }

    suspend fun mergeArchiveOwnerPhoneAliases(archiveId: Long, aliases: List<String>) {
        val archive = smsDao.getArchive(archiveId) ?: throw IllegalArgumentException("الأرشيف المحدد غير موجود.")
        val merged = encodeOwnerPhoneAliases(archive.ownerPhone, listOf(archive.ownerPhoneAliases) + aliases)
        if (merged != archive.ownerPhoneAliases) smsDao.updateArchiveOwnerPhoneAliases(archiveId, merged, System.currentTimeMillis())
    }

    suspend fun updateArchiveCollection(archiveId: Long, collectionName: String?, collectionId: String?) {
        require(smsDao.getArchive(archiveId) != null) { "الأرشيف المحدد غير موجود." }
        val cleanName = collectionName?.trim()?.takeIf(String::isNotBlank)
        require(cleanName == null || !collectionId.isNullOrBlank()) { "معرّف المسار مطلوب عند ربط الأرشيف بمسار جماعي." }
        smsDao.updateArchiveCollection(archiveId, cleanName, if (cleanName == null) null else collectionId?.trim(), System.currentTimeMillis())
    }

    suspend fun renameArchive(archiveId: Long, rawName: String) {
        val name = rawName.trim()
        require(name.isNotEmpty()) { "اسم الأرشيف مطلوب." }
        require(smsDao.getArchive(archiveId) != null) { "الأرشيف المحدد غير موجود." }
        smsDao.renameArchive(archiveId, name, System.currentTimeMillis())
    }

    suspend fun hasCompletedSourceFile(archiveId: Long, contentHash: String): Boolean =
        smsDao.findCompletedFileByHash(archiveId, contentHash) != null

    suspend fun registerSourceFile(
        archiveId: Long,
        fileName: String,
        contentHash: String
    ): Long {
        require(smsDao.getArchive(archiveId) != null) { "الأرشيف المحدد غير موجود." }
        return smsDao.insertArchiveFile(
            SmsArchiveFileEntity(
                archiveId = archiveId,
                fileName = fileName,
                contentHash = contentHash,
                importedAt = System.currentTimeMillis()
            )
        )
    }

    /**
     * Inserts bounded chunks and skips exact message duplicates already present in this archive,
     * even when they originate from a different workbook. Non-identical rows remain distinct.
     */
    suspend fun insertMessageBatches(
        archiveId: Long,
        messages: Sequence<SmsMessageEntity>,
        batchSize: Int = 40,
        onBatchCommitted: suspend (Long) -> Unit = {}
    ): Long {
        require(batchSize in 1..100) { "حجم دفعة الرسائل خارج النطاق الآمن." }
        var inserted = 0L
        val batch = ArrayList<SmsMessageEntity>(batchSize)
        for (message in messages) {
            require(message.archiveId == archiveId) { "لا يجوز خلط رسائل أرشيفات مختلفة." }
            batch.add(message)
            if (batch.size >= batchSize) {
                inserted += smsDao.insertMessagesDeduplicated(batch.toList()).count { it != -1L }
                batch.clear()
                onBatchCommitted(inserted)
            }
        }
        if (batch.isNotEmpty()) {
            inserted += smsDao.insertMessagesDeduplicated(batch.toList()).count { it != -1L }
            onBatchCommitted(inserted)
        }
        smsDao.touchArchive(archiveId, System.currentTimeMillis())
        return inserted
    }

    suspend fun findConversations(archiveId: Long, rawPhone: String): List<SmsConversationSummary> {
        val normalized = PhoneNormalizer.normalize(rawPhone, "YE")
        require(normalized.isValid && normalized.normalizedPhone.isNotBlank()) {
            "رقم الهاتف غير صالح أو غير مكتمل."
        }
        return smsDao.findConversations(archiveId, normalized.normalizedPhone)
    }

    /** Finds one SMS archive/source link when the number is the owner, a message endpoint, or in a body. */
    suspend fun findAssociationsAcrossArchives(rawPhone: String): List<SmsArchiveAssociation> {
        val normalized = PhoneNormalizer.normalize(rawPhone, "YE")
        require(normalized.isValid && normalized.normalizedPhone.isNotBlank()) {
            "أدخل رقم هاتف صالحاً للبحث في ارتباطات رسائل SMS."
        }
        val lookupPhone = normalized.normalizedPhone
        val tokens = SmsPhoneLookupTokens.from(normalized)
        val candidates = smsDao.findPhoneReferenceCandidates(
            SmsPhoneReferenceSql.associationCandidates(lookupPhone, tokens)
        )
        val matches = candidates.filter { candidate ->
            candidate.senderNormalized == lookupPhone ||
                candidate.receiverNormalized == lookupPhone ||
                SmsPhoneReferenceMatcher.containsReference(candidate.ownerPhone.orEmpty(), tokens) ||
                SmsPhoneReferenceMatcher.containsReference(candidate.body, tokens)
        }
        return matches
            .groupBy { it.archiveId to it.sourceFileId }
            .map { (_, items) ->
                val latest = items.maxBy { it.timestampMs }
                SmsArchiveAssociation(
                    archiveId = latest.archiveId,
                    archiveName = latest.archiveName,
                    sourceFileId = latest.sourceFileId,
                    sourceFileName = latest.sourceFileName,
                    peerPhone = lookupPhone,
                    lastTimestamp = latest.timestampMs,
                    messageCount = items.size.toLong(),
                    lastMessageBody = latest.body,
                    peerName = items.asSequence().sortedByDescending { it.timestampMs }
                        .map { it.peerNameRaw.trim() }.firstOrNull(String::isNotBlank),
                    ownerName = latest.ownerName,
                    ownerPhone = latest.ownerPhone
                )
            }
            .sortedByDescending { it.lastTimestamp }
    }

    suspend fun getAssociationConversation(
        archiveId: Long,
        sourceFileId: Long,
        rawLookupPhone: String,
        limit: Int = 500,
        offset: Int = 0
    ): List<SmsMessageEntity> {
        val normalizedLookup = PhoneNormalizer.normalize(rawLookupPhone, "YE")
        require(normalizedLookup.isValid && normalizedLookup.normalizedPhone.isNotBlank()) {
            "رقم الهاتف محل البحث غير صالح."
        }
        val lookupPhone = normalizedLookup.normalizedPhone
        val tokens = SmsPhoneLookupTokens.from(normalizedLookup)
        val ownerMatches = SmsPhoneReferenceMatcher.containsReference(
            smsDao.getArchive(archiveId)?.ownerPhone.orEmpty(), tokens
        )
        val pageSize = 500
        val safeLimit = limit.coerceIn(1, 1000)
        val safeOffset = offset.coerceAtLeast(0)
        val matched = ArrayList<SmsMessageEntity>(safeLimit + safeOffset)
        var candidateOffset = 0
        var hasMoreCandidates = true
        val targetCount = safeOffset + safeLimit

        while (matched.size < targetCount && hasMoreCandidates) {
            val batch = smsDao.getPhoneReferenceMessageCandidates(
                SmsPhoneReferenceSql.conversationCandidates(
                    archiveId, sourceFileId, lookupPhone, tokens, ownerMatches,
                    limit = pageSize, offset = candidateOffset
                )
            )
            if (batch.isEmpty()) break
            candidateOffset += batch.size
            hasMoreCandidates = batch.size == pageSize
            for (message in batch) {
                if (ownerMatches ||
                    message.senderNormalized == lookupPhone ||
                    message.receiverNormalized == lookupPhone ||
                    SmsPhoneReferenceMatcher.containsReference(message.body, tokens)
                ) {
                    matched += message
                    if (matched.size >= targetCount) break
                }
            }
        }
        return matched.drop(safeOffset).take(safeLimit)
    }

    suspend fun getConversation(
        archiveId: Long,
        rawLookupPhone: String,
        rawPeerPhone: String,
        limit: Int = 500,
        offset: Int = 0
    ): List<SmsMessageEntity> {
        val lookup = PhoneNormalizer.normalize(rawLookupPhone, "YE")
        val peer = PhoneNormalizer.normalize(rawPeerPhone, "YE")
        require(lookup.isValid && peer.isValid) { "تعذر التحقق من رقمي المحادثة." }
        return smsDao.getConversationMessages(
            archiveId = archiveId,
            lookupPhone = lookup.normalizedPhone,
            peerPhone = peer.normalizedPhone,
            limit = limit.coerceIn(1, 1000),
            offset = offset.coerceAtLeast(0)
        )
    }

    suspend fun searchMessagesAcrossArchives(rawQuery: String, limit: Int = 200): List<SmsMessageSearchHit> {
        val query = rawQuery.trim()
        require(query.length >= 2) { "أدخل حرفين على الأقل للبحث في نص الرسائل." }
        return smsDao.searchMessagesAcrossArchives(query, limit.coerceIn(1, 200))
    }

    suspend fun getMessagePairConversation(
        archiveId: Long,
        senderPhone: String,
        receiverPhone: String,
        limit: Int = 1000,
        offset: Int = 0,
        startTimestampMs: Long? = null,
        endTimestampMs: Long? = null
    ): List<SmsMessageEntity> = smsDao.getMessagePairConversationMessages(
        archiveId = archiveId,
        senderPhone = senderPhone,
        receiverPhone = receiverPhone,
        startTimestampMs = startTimestampMs,
        endTimestampMs = endTimestampMs,
        limit = limit.coerceIn(1, 1000),
        offset = offset.coerceAtLeast(0)
    )

    suspend fun namesForPhone(rawPhone: String): List<String> {
        val normalized = PhoneNormalizer.normalize(rawPhone, "YE")
        if (!normalized.isValid) return emptyList()
        return directoryDao.lookupCallerNames(
            normalizedPhone = normalized.normalizedPhone,
            nationalDigits = normalized.nationalDigits
        ).map { it.rawName }.distinct()
    }

    suspend fun deleteArchive(archiveId: Long) {
        smsDao.deleteArchive(archiveId)
    }
}
