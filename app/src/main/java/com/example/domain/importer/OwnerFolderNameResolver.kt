package com.example.domain.importer

import com.example.domain.normalization.ArabicNormalizer
import java.util.Locale

/** Resolves a source owner from the nearest meaningful personal folder. */
object OwnerFolderNameResolver {
    private val genericNames = setOf(
        "تفريغ", "تفريغات", "عام", "سنة", "سنوات", "السنوات", "شهر", "اشهر", "الشهور",
        "contacts", "contact", "phonebook", "phonebooks", "sms", "messages", "message",
        "year", "years", "month", "months", "new contacts", "أسماء", "الاسماء", "الأسماء", "الأرقام",
        "inbox", "sent", "دليل", "ارقام", "جهات", "جهات الاتصال", "رسائل",
        "مجلد جديد", "new folder", "newfolder", "downloads", "download", "documents", "document",
        "backups", "backup", "exports", "export", "files", "storage", "internal storage",
        "external storage", "shared", "root", "dcim", "android", "media", "data",
        "import", "imports", "temp", "tmp"
    )
    private val monthNames = setOf(
        "يناير", "فبراير", "مارس", "ابريل", "مايو", "يونيو", "يونيه", "يوليو",
        "اغسطس", "سبتمبر", "اكتوبر", "نوفمبر", "ديسمبر",
        "january", "february", "march", "april", "may", "june", "july",
        "august", "september", "october", "november", "december",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "oct", "nov", "dec"
    )
    private val normalizedGeneric = genericNames.map(::normalizeToken).toSet()
    private val normalizedMonths = monthNames.map(::normalizeToken).toSet()

    fun resolve(pathSegments: List<String>, fileName: String): String =
        pathSegments.asReversed().firstOrNull { it.isNotBlank() && !isGenericFolder(it) }
            ?.let { cleanOwnerName(it) }
            ?: cleanFileName(fileName)

    fun isGenericFolder(value: String): Boolean {
        val token = normalizeToken(value)
        if (token.isBlank() || token in normalizedGeneric || token in normalizedMonths) return true
        val ascii = ArabicNormalizer.normalizeDigitsToAscii(token)
        val year = Regex("20(1[5-9]|2[0-9]|30)")
        if (ascii.matches(year) ||
            ascii.matches(Regex("(0?[1-9]|1[0-2])")) ||
            ascii.matches(Regex("شهر(0?[1-9]|1[0-2])"))
        ) return true
        if (ascii.matches(Regex("\\d{4}([_-]?\\d{2}){1,2}"))) return true
        if (ascii.matches(Regex("\\d{1,2}[-_/]\\d{1,2}[-_/]20\\d{2}"))) return true
        if (ascii.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))) return true
        val prefix = ascii.replace(Regex("^(تفريغات|تفريغ|السنوات|سنوات|سنه|عام)"), "")
        if (prefix.matches(year)) return true
        return normalizedMonths.any { month ->
            ascii.startsWith(month) && ascii.removePrefix(month).matches(year)
        }
    }

    fun cleanFileName(fileName: String): String =
        cleanOwnerName(fileName.substringBeforeLast('.', fileName))

    private fun cleanOwnerName(value: String): String =
        value.replace(Regex("[_]+"), " ").replace(Regex("\\s+"), " ").trim()
            .ifBlank { "مصدر مستورد" }

    private fun normalizeToken(value: String): String =
        ArabicNormalizer.normalize(value).lowercase(Locale.ROOT).replace(Regex("[\\s_\\-]+"), "")
}
