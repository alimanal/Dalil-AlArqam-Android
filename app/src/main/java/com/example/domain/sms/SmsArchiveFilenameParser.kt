package com.example.domain.sms

import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.ArabicNormalizer

/** Optional owner identity inferred from a consistently named source workbook. */
data class SmsArchiveOwnerSuggestion(
    val ownerName: String?,
    val ownerPhone: String?,
    val ownerPhones: List<String> = listOfNotNull(ownerPhone),
    val primaryPhoneFromFile: Boolean = false
)

object SmsArchiveFilenameParser {
    /**
     * Filenames are only an early exclusion hint; workbook contents are still classified
     * independently. Call-history exports are never SMS sources and should not be staged.
     */
    fun isExcludedNonSmsFileName(fileName: String): Boolean {
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val stem = leaf.substringBeforeLast('.', leaf)
        // [مُعدل] افحص الاسم كاملاً بعد إزالة المسافات والرموز وتوحيد أشكال الحروف العربية.
        // يتم استدعاء هذا الفلتر قبل النسخ المرحلي أو فتح مصنف Excel.
        val token = ArabicNormalizer.normalize(stem).lowercase().filter(Char::isLetterOrDigit)
        val excludedNameTokens = listOf(
            "contacts", "contact", "callhisto", "callhistory", "calllog", "callrecord",
            "ارقام", "دليلالهاتف", "سجلالمكالمات", "سجلمكالمات", "تاريخالمكالمات"
        )
        return excludedNameTokens.any(token::contains)
    }

    private val phoneCandidate = Regex(
        "(?<![\\p{L}\\p{N}])(?:\\+|00)?[0-9٠-٩۰-۹](?:[0-9٠-٩۰-۹\\s().-]{4,}[0-9٠-٩۰-۹])?(?![\\p{L}\\p{N}])"
    )

    fun parse(fileName: String): SmsArchiveOwnerSuggestion {
        val stem = fileName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("\\.(xlsx|xlsm|xls|csv|tsv)$", RegexOption.IGNORE_CASE), "")
            .trim()
        if (stem.isBlank()) {
            return SmsArchiveOwnerSuggestion(null, null)
        }
        val match = phoneCandidate.find(stem)
        val parsed = match?.value?.trim()?.let { PhoneNormalizer.normalize(it, "YE") }
        val phone = parsed?.normalizedPhone?.takeIf { parsed.isValid && it.isNotBlank() }
        val automaticNameToken = stem.lowercase()
            .filter(Char::isLetterOrDigit)
        val isAutomaticName = OwnerFolderNameResolver.isGenericFolder(stem) || listOf(
            "sms", "messages", "message", "export", "backup", "dump",
            "file", "document", "contacts", "contact", "phonebook", "data",
            "رسائل", "الرسائل", "صادر", "صادرة", "وارد", "واردة", "تفريغ", "تفريغات",
            "نسخة", "احتياطي", "تصدير"
        ).any(automaticNameToken::startsWith)
        val name = (if (match != null) stem.removeRange(match.range) else stem)
            .replace(Regex("""[ _-]+"""), " ")
            .trim()
            .takeIf { candidate -> !isAutomaticName && candidate.any(Char::isLetter) }
        return SmsArchiveOwnerSuggestion(name, phone, primaryPhoneFromFile = phone != null)
    }

    fun mergeFolderIdentity(fileName: String, folder: com.example.domain.importer.OwnerFolderIdentity): SmsArchiveOwnerSuggestion {
        val fromFile = parse(fileName)
        return SmsArchiveOwnerSuggestion(
            ownerName = folder.ownerName ?: fromFile.ownerName,
            ownerPhone = fromFile.ownerPhone ?: folder.normalizedPhoneNumbers.firstOrNull(),
            ownerPhones = (listOfNotNull(fromFile.ownerPhone) + folder.normalizedPhoneNumbers).distinct(),
            primaryPhoneFromFile = fromFile.ownerPhone != null
        )
    }

    fun fallbackDisplayName(fileName: String): String {
        val stem = fileName.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("\\.(xlsx|xlsm|xls|csv|tsv)$", RegexOption.IGNORE_CASE), "")
            .trim()
        return stem.ifBlank { "تفريغ رسائل SMS" }
    }

    fun archiveDisplayName(ownerName: String?, ownerPhone: String?): String {
        val name = ownerName?.trim().orEmpty()
        val phone = ownerPhone?.trim().orEmpty()
        return when {
            name.isNotEmpty() && phone.isNotEmpty() -> "$name — $phone"
            name.isNotEmpty() -> name
            phone.isNotEmpty() -> phone
            else -> "أرشيف هاتف"
        }
    }
}