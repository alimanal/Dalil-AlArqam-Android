package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import java.util.Locale

data class OwnerFolderIdentity(
    val ownerName: String?,
    val rawPhoneNumbers: List<String>,
    val normalizedPhoneNumbers: List<String>
) {
    val primaryPhone: String? get() = normalizedPhoneNumbers.firstOrNull()
}

data class FolderOwnerSelection(
    val key: String,
    val folderName: String,
    val ownerName: String,
    val rawPhoneNumbers: List<String>,
    val normalizedPhoneNumbers: List<String>,
    val folderSegments: List<String>,
    /** Index in the selected tree path; null means the filename is the only available identity. */
    val folderDepth: Int?
)

data class FolderOwnerGroupPreview(
    val key: String,
    val folderName: String,
    val ownerName: String,
    val fileCount: Int,
    /** Full selected-root-relative path, shown only when equal owner labels would be ambiguous. */
    val contextLabel: String = ""
)

enum class FolderSelectionKind { PERSONAL_ARCHIVE, COLLECTION }

data class FolderSelectionAnalysis(
    val kind: FolderSelectionKind,
    val folderName: String,
    val owner: OwnerFolderIdentity,
    val containsDifferentPersonalSubfolders: Boolean
)

/** Resolves a handset owner from the nearest meaningful folder and keeps every verified number. */
object OwnerFolderNameResolver {
    private val genericNames = setOf(
        "تفريغ", "تفريغات", "عام", "سنة", "سنوات", "السنوات", "شهر", "اشهر", "الشهور",
        "contacts", "contact", "phonebook", "phonebooks", "sms", "messages", "message",
        "chat", "chats", "conversation", "conversations", "text messages", "texts",
        "دردشة", "الدردشة", "محادثة", "محادثات", "المحادثات", "الرسائل", "رسائل نصية", "الرسائل النصية",
        "year", "years", "month", "months", "new contacts", "أسماء", "الاسماء", "الأسماء", "الأرقام",
        "inbox", "sent", "دليل", "ارقام", "جهات", "جهات الاتصال", "رسائل",
        "مجلد جديد", "new folder", "newfolder", "downloads", "download", "documents", "document",
        "backups", "backup", "exports", "export", "files", "storage", "internal storage",
        "external storage", "shared", "root", "dcim", "android", "media", "data",
        "sms export", "sms backup", "sms dump", "messages export", "messages backup", "message dump", "exported sms",
        "contact to excel", "contacts to excel", "excel contacts", "vcf to excel",
        "sms backup and restore", "super backup", "all backup", "export contacts",
        "phone contacts", "sim contacts", "sim", "phone", "device", "whatsapp", "telegram", "viber",
        "vcf", "vcard", "vcards", "contact export", "contacts export",
        "numbers", "number", "archive", "archives", "sim card", "device storage", "phone storage",
        "phone backup", "contact backup", "contacts backup",
        "import", "imports", "temp", "tmp", "misc", "other", "others", "unknown", "unnamed", "owner", "user", "users", "personal", "private", "temp files", "data files"
    )
    private val monthNames = setOf(
        "يناير", "فبراير", "مارس", "ابريل", "مايو", "يونيو", "يونيه", "يوليو",
        "اغسطس", "سبتمبر", "اكتوبر", "نوفمبر", "ديسمبر",
        "january", "february", "march", "april", "may", "june", "july",
        "august", "september", "october", "november", "december",
        "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"
    )
    private val normalizedGeneric = genericNames.map(::normalizeToken).toSet()
    private val normalizedMonths = monthNames.map(::normalizeToken).toSet()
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

    fun parseIdentity(folderName: String): OwnerFolderIdentity {
        val source = removeCopySuffix(
            folderName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""\.(xlsx|xlsm|xls|csv|tsv)$""", RegexOption.IGNORE_CASE), "")
                .trim()
        )
        val matches = phoneCandidate.findAll(source).filter { match ->
            val digitCount = match.value.count(Char::isDigit)
            digitCount in 9..15 && PhoneNormalizer.normalize(match.value.trim(), "YE").isValid
        }.toList()
        val rawPhones = matches.map { it.value.trim() }.distinct()
        val normalizedPhones = rawPhones.mapNotNull { raw ->
            PhoneNormalizer.normalize(raw, "YE").takeIf { it.isValid }?.normalizedPhone
        }.distinct()
        val name = buildString {
            var cursor = 0
            matches.forEach { match ->
                append(source.substring(cursor, match.range.first))
                append(' ')
                cursor = match.range.last + 1
            }
            append(source.substring(cursor))
        }.replace(Regex("""[\s_.,،;|–—-]+"""), " ").trim()
            .takeIf { candidate -> candidate.any(Char::isLetter) }
            ?.takeUnless { isGenericFolder(it) }
        return OwnerFolderIdentity(name, rawPhones, normalizedPhones)
    }

    fun analyzeSelection(selectedFolderName: String, childFolderNames: List<String>): FolderSelectionAnalysis {
        val owner = parseIdentity(selectedFolderName)
        val childIdentities = childFolderNames.filterNot(::isGenericFolder).map(::parseIdentity)
        val differentChildren = childIdentities.any { child ->
            val sameName = !owner.ownerName.isNullOrBlank() &&
                child.ownerName?.equals(owner.ownerName, ignoreCase = true) == true
            val samePhone = owner.normalizedPhoneNumbers.isNotEmpty() &&
                child.normalizedPhoneNumbers.any(owner.normalizedPhoneNumbers::contains)
            val phoneConflict = child.normalizedPhoneNumbers.isNotEmpty() && !samePhone
            val hasIdentity = !child.ownerName.isNullOrBlank() || child.normalizedPhoneNumbers.isNotEmpty()
            hasIdentity && (phoneConflict || (!sameName && !samePhone))
        }
        val kind = if (isGenericFolder(selectedFolderName) || differentChildren || owner.ownerName.isNullOrBlank()) {
            FolderSelectionKind.COLLECTION
        } else {
            FolderSelectionKind.PERSONAL_ARCHIVE
        }
        return FolderSelectionAnalysis(kind, selectedFolderName, owner, differentChildren)
    }


    /**
     * Resolves a folder owner using an explicit, user-selected depth.
     * Level 1 is the directory immediately below the selected root; level 2 is its child.
     * Auto mode chooses the nearest meaningful owner folder and skips technical/device folders.
     */
    fun resolveAtLevel(
        pathSegments: List<String>,
        fileName: String,
        level: Int
    ): FolderOwnerSelection {
        val folderIndex = when (level) {
            1 -> 1.takeIf { pathSegments.size > it }
            2 -> 2.takeIf { pathSegments.size > it }
            else -> pathSegments.indices.reversed().firstOrNull { index ->
                val segment = pathSegments[index]
                segment.isNotBlank() && !isGenericFolder(segment) &&
                    hasOwnerSignal(parseIdentity(segment))
            }
        }
        if (folderIndex != null) {
            val folderName = pathSegments[folderIndex].trim()
            val identity = parseIdentity(folderName)
            val ownerName = identity.ownerName?.takeIf(String::isNotBlank) ?: folderName
            val prefix = pathSegments.take(folderIndex + 1)
            return FolderOwnerSelection(
                key = stableFolderKey(prefix),
                folderName = folderName,
                ownerName = ownerName,
                rawPhoneNumbers = identity.rawPhoneNumbers,
                normalizedPhoneNumbers = identity.normalizedPhoneNumbers,
                folderSegments = prefix,
                folderDepth = folderIndex
            )
        }

        val fileIdentity = parseIdentity(fileName)
        val ownerName = fileIdentity.ownerName
            ?.takeIf { fileIdentity.normalizedPhoneNumbers.isNotEmpty() }
            ?: cleanFileName(fileName)
        val fileKey = stableFolderKey(pathSegments + fileName)
        return FolderOwnerSelection(
            key = "file:" + fileKey,
            folderName = cleanFileName(fileName),
            ownerName = ownerName,
            rawPhoneNumbers = fileIdentity.rawPhoneNumbers,
            normalizedPhoneNumbers = fileIdentity.normalizedPhoneNumbers,
            folderSegments = emptyList(),
            folderDepth = null
        )
    }

    /** Creates a path key that distinguishes same-named owners under different parent folders. */
    private fun stableFolderKey(segments: List<String>): String =
        segments.joinToString("/") { segment ->
            ArabicNormalizer.normalizeDigitsToAscii(segment.trim().lowercase(Locale.ROOT))
                .replace(Regex("\\s+"), " ")
        }

    fun resolveIdentity(pathSegments: List<String>, fileName: String): OwnerFolderIdentity {
        pathSegments.asReversed().firstNotNullOfOrNull { segment ->
            if (segment.isBlank() || isGenericFolder(segment)) {
                null
            } else {
                parseIdentity(segment).takeIf(::hasOwnerSignal)
            }
        }?.let { return it }
        return parseIdentity(fileName)
    }

    /** Stable identity for a personal folder inside a collection when no verified phone exists. */
    fun identityFolderKey(pathSegments: List<String>, collectionId: String?): String? {
        if (pathSegments.isEmpty()) return null
        val identities = pathSegments.map(::parseIdentity)
        val nearestIndex = identities.indexOfLast { hasOwnerSignal(it) }
        if (nearestIndex < 0) return null
        val stablePath = pathSegments.take(nearestIndex + 1)
            .map { segment ->
                ArabicNormalizer.normalizeDigitsToAscii(segment.trim().lowercase())
                    .replace(Regex("\\s+"), " ")
            }
            .filter(String::isNotBlank)
        if (stablePath.isEmpty()) return null
        val scope = collectionId?.trim()?.takeIf(String::isNotBlank) ?: "collection"
        return "sms-owner-folder:" + scope + ":" + stablePath.joinToString("/")
    }

    fun resolve(pathSegments: List<String>, fileName: String): String {
        // Search all ancestors, not only the first non-technical directory: intermediary
        // labels such as "misc" or numeric subfolders are not owner identities.
        val folderOwner = pathSegments.asReversed()
            .asSequence()
            .filter { it.isNotBlank() && !isGenericFolder(it) }
            .map(::parseIdentity)
            .firstOrNull { it.ownerName?.isNotBlank() == true && hasOwnerSignal(it) }
            ?.ownerName
            ?.takeIf(String::isNotBlank)
        if (folderOwner != null) return folderOwner

        // A filename is an owner identity only when it carries a verified phone number.
        // Otherwise retain the clean filename as a source label (not a guessed person name).
        val fileIdentity = parseIdentity(fileName)
        return fileIdentity.ownerName
            ?.takeIf { fileIdentity.normalizedPhoneNumbers.isNotEmpty() }
            ?: cleanFileName(fileName)
    }

    fun isGenericFolder(value: String): Boolean {
        val token = normalizeToken(value)
        if (token.isBlank() || token in normalizedGeneric || token in normalizedMonths) return true
        val ascii = ArabicNormalizer.normalizeDigitsToAscii(token)
        val technicalToken = ascii.replace(Regex("[^\\p{L}\\p{N}]"), "")
        // Equivalent to .*to\\s*excel.* and .*backup.* / .*export.* after removing
        // spacing and punctuation, so separators and suffixes cannot make app folders look personal.
        if (technicalToken.matches(Regex("(?:phone|mobile|device|handset|جوال|هاتف|موبايل)\\d*")) ||
            technicalToken.contains("toexcel") ||
            technicalToken.contains("backup") ||
            technicalToken.contains("export") ||
            listOf("whatsapp", "telegram", "viber").any(technicalToken::contains)
        ) return true
        val year = Regex("20(1[5-9]|2[0-9]|30)")
        if (ascii.matches(year) ||
            ascii.matches(Regex("(0?[1-9]|1[0-2])")) ||
            ascii.matches(Regex("شهر(0?[1-9]|1[0-2])"))
        ) return true
        if (ascii.matches(Regex("""20(1[5-9]|2[0-9]|30)\d{2,4}"""))) return true
        if (ascii.matches(Regex("""\d{1,2}[-_/]\d{1,2}[-_/]20\d{2}"""))) return true
        if (ascii.matches(Regex("""[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"""))) return true

        // Generic storage/export labels often carry a year, month, or date suffix.
        val genericPrefixes = normalizedGeneric.sortedByDescending(String::length)
        var suffix = ascii
        while (true) {
            val prefix = genericPrefixes.firstOrNull(suffix::startsWith) ?: break
            suffix = suffix.removePrefix(prefix)
        }
        if (suffix.isNotBlank()) {
            if (suffix in normalizedMonths ||
                suffix.matches(year) ||
                suffix.matches(Regex("""20(1[5-9]|2[0-9]|30)\d{2,4}""")) ||
                suffix.matches(Regex("""(0?[1-9]|1[0-2])""")) ||
                suffix.matches(Regex("""شهر(0?[1-9]|1[0-2])""")) ||
                suffix.matches(Regex("""\d{1,2}(?:0[1-9]|1[0-2])20\d{2}"""))
            ) return true
            if (normalizedMonths.any { month ->
                    suffix.startsWith(month) && suffix.removePrefix(month).matches(year)
                }) return true
            if (normalizedMonths.any { month ->
                    Regex("""\d{1,2}${Regex.escape(month)}20\d{2}""").matches(suffix)
                }) return true
        }
        return normalizedMonths.any { month ->
            ascii.startsWith(month) && ascii.removePrefix(month).matches(year)
        }
    }

    fun cleanFileName(fileName: String): String {
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\')
        val stem = leaf.replace(Regex("""\.(xlsx|xlsm|xls|csv|tsv)$""", RegexOption.IGNORE_CASE), "")
        return cleanOwnerName(stem)
    }

    /**
     * A folder is a person-owner candidate only when it contains a phone, Arabic name text,
     * or a multi-token name. This prevents one-word technical path labels from hiding the
     * actual owner folder above them.
     */
    private fun hasOwnerSignal(identity: OwnerFolderIdentity): Boolean {
        if (identity.normalizedPhoneNumbers.isNotEmpty()) return true
        val name = identity.ownerName?.trim().orEmpty()
        if (name.isBlank()) return false
        val containsArabic = Regex("[\\u0600-\\u06FF]").containsMatchIn(name)
        val tokenCount = name.split(Regex("\\s+")).count(String::isNotBlank)
        // [مُعدل] اسم شخص لاتيني من كلمة واحدة مثل Ahmed أو John يُقبل أيضاً؛
        // أسماء المجلدات التقنية الشائعة مستبعدة مسبقاً عبر isGenericFolder.
        return containsArabic || tokenCount >= 2 || (name.length >= 3 && !isGenericFolder(name))
    }

    private fun cleanOwnerName(value: String): String =
        removeCopySuffix(value).replace(Regex("[_]+"), " ").replace(Regex("""\s+"""), " ").trim()
            .ifBlank { "مصدر مستورد" }

    private fun normalizeToken(value: String): String =
        ArabicNormalizer.normalize(value).lowercase(Locale.ROOT).replace(Regex("[\\s_\\-]+"), "")
}
