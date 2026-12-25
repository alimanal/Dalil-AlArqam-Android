package com.example.domain.sms

import com.example.domain.importer.OwnerFolderNameResolver
import com.example.domain.normalization.PhoneNormalizer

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
     * independently. Contact and call-history exports are never SMS sources and should not be staged.
     */
    fun isExcludedNonSmsFileName(fileName: String): Boolean {
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val stem = leaf.substringBeforeLast('.', leaf)
        val token = stem.lowercase().filter(Char::isLetterOrDigit)
        return token.startsWith("callhisto") ||
            token.startsWith("callhistory") ||
            token.startsWith("calllog") ||
            token.startsWith("callrecord") ||
            token.startsWith("سجلالمكالمات") ||
            token.startsWith("سجلمكالمات") ||
            token.startsWith("تاريخالمكالمات") ||
            token.startsWith("contact") ||
            token.startsWith("phonebook") ||
            token.startsWith("دليلالهاتف") ||
            token.startsWith("جهاتالاتصال")
    }

    // Permit a phone number to start directly after an Arabic/Latin name. The
    // left boundary excludes digits from a longer number, while the right boundary
    // prevents letters or digits from being absorbed into the phone token.
    private val phoneCandidate = Regex(
        """(?<![\p{N}])(?:\+|00)?[0-9٠-٩۰-۹](?:[0-9٠-٩۰-۹\s().]*[0-9٠-٩۰-۹])?(?![\p{L}\p{N}])"""
    )
    private val copySuffix = Regex(
        """(?:\s*[-_]*\s*\(\s*\d{1,3}\s*\)|\s*_\s*\d{1,3}|\s*--+)+\s*$"""
    )

    private fun removeCopySuffix(value: String): String {
        var cleaned = value.trim()
        while (true) {
            val next = copySuffix.replace(cleaned, "").trim()
            if (next == cleaned) return cleaned
            cleaned = next
        }
    }

    private fun findPhoneMatch(value: String) = phoneCandidate.findAll(value).firstOrNull { candidate ->
        val digitCount = candidate.value.count { it in '0'..'9' || it in '٠'..'٩' || it in '۰'..'۹' }
        digitCount in 9..15 && PhoneNormalizer.normalize(candidate.value.trim(), "YE").isValid
    }

    fun parse(fileName: String): SmsArchiveOwnerSuggestion {
        val stem = removeCopySuffix(
            fileName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""\.(xlsx|xlsm|xls|csv|tsv)$""", RegexOption.IGNORE_CASE), "")
                .trim()
        )
        if (stem.isBlank()) {
            return SmsArchiveOwnerSuggestion(null, null)
        }
        val match = findPhoneMatch(stem)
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
        val stem = removeCopySuffix(
            fileName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""\.(xlsx|xlsm|xls|csv|tsv)$""", RegexOption.IGNORE_CASE), "")
                .trim()
        )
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