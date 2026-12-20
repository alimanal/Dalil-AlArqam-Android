package com.example.domain.importer
import com.example.domain.normalization.ArabicNormalizer
import java.util.Locale

/** Resolves a source owner from the nearest meaningful parent folder. */
object OwnerFolderNameResolver {
    private val genericNames = setOf(
        "تفريغ", "تفريغات", "عام", "سنة", "سنوات", "السنوات", "شهر", "اشهر", "الشهور",
        "contacts", "contact", "phonebook", "phonebooks", "sms", "messages", "message",
        "year", "years", "month", "months", "new contacts", "أسماء", "الاسماء", "الأسماء", "الأرقام",
        "inbox", "sent", "دليل", "ارقام", "جهات", "جهات الاتصال", "رسائل",
        "مجلد جديد", "new folder", "newfolder"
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

    fun resolve(pathSegments: List<String>, fileName: String): String {
        pathSegments.asReversed().firstOrNull { it.isNotBlank() && !isGenericFolder(it) }
            ?.let { return it.trim() }
        return cleanFileName(fileName)
    }

    fun isGenericFolder(value: String): Boolean {
        val token = normalizeToken(value)
        if (token.isBlank() || token in normalizedGeneric || token in normalizedMonths) return true
        val ascii = ArabicNormalizer.normalizeDigitsToAscii(token)
        val year = Regex("20(1[5-9]|2[0-9]|30)")
        if (ascii.matches(year) || ascii.matches(Regex("(0?[1-9]|1[0-2])")) ||
            ascii.matches(Regex("شهر(0?[1-9]|1[0-2])"))) return true
        val prefix = ascii.replace(Regex("^(تفريغات|تفريغ|السنوات|سنوات|سنه|عام)"), "")
        if (prefix.matches(year)) return true
        return normalizedMonths.any { month ->
            ascii.startsWith(month) && ascii.removePrefix(month).matches(year)
        }
    }

    fun cleanFileName(fileName: String): String =
        fileName.substringBeforeLast('.', fileName).replace(Regex("[_]+"), " ")
            .replace(Regex("\\s+"), " ").trim().ifBlank { "مصدر مستورد" }

    private fun normalizeToken(value: String): String =
        ArabicNormalizer.normalize(value).lowercase(Locale.ROOT).replace(Regex("[\\s_\\-]+"), "")
}
