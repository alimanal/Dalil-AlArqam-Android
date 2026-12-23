package com.example.domain.sms

import com.example.data.db.dao.SmsArchiveOverview
import java.util.Calendar
import java.util.Locale

data class SmsArchivePeriodSelection(
    val year: Int?,
    val month: Int?
)

data class SmsFolderBatchRoute(
    val id: String,
    val folderName: String,
    val suggestedYear: Int?,
    val suggestedMonth: Int?,
    val targetYear: Int?,
    val targetMonth: Int?
)

data class SmsArchiveMonthGroup(
    val year: Int,
    val month: Int?,
    val archives: List<SmsArchiveOverview>,
    val archiveCount: Int,
    val messageCount: Long
)

data class SmsArchiveYearGroup(
    val year: Int,
    val months: List<SmsArchiveMonthGroup>,
    val archiveCount: Int,
    val messageCount: Long
)

data class SmsArchiveHierarchy(
    val years: List<SmsArchiveYearGroup>,
    val generalArchives: List<SmsArchiveOverview>
)

/** Pure period parsing and hierarchy projection; no archive records are mutated here. */
object SmsArchivePeriod {
    val monthNames = listOf(
        "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
        "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر"
    )

    private val monthAliases = listOf(
        listOf("يناير", "كانون الثاني", "january", "jan"),
        listOf("فبراير", "شباط", "february", "feb"),
        listOf("مارس", "آذار", "march", "mar"),
        listOf("أبريل", "ابريل", "نيسان", "april", "apr"),
        listOf("مايو", "أيار", "may"),
        listOf("يونيو", "حزيران", "june", "jun"),
        listOf("يوليو", "تموز", "july", "jul"),
        listOf("أغسطس", "اغسطس", "آب", "august", "aug"),
        listOf("سبتمبر", "أيلول", "september", "sep"),
        listOf("أكتوبر", "اكتوبر", "تشرين الأول", "october", "oct"),
        listOf("نوفمبر", "تشرين الثاني", "november", "nov"),
        listOf("ديسمبر", "كانون الأول", "december", "dec")
    )

    fun monthLabel(month: Int?): String =
        month?.takeIf { it in 1..12 }?.let { "%02d - %s".format(Locale.ROOT, it, monthNames[it - 1]) }
            ?: "سنة كاملة / بدون شهر"

    fun periodLabel(year: Int?, month: Int?): String = when {
        year == null -> "أرشيفات عامة / بدون سنة"
        month == null -> "أرشيف عام $year"
        month in 1..12 -> "شهر ${monthLabel(month)} $year"
        else -> "أرشيف عام $year"
    }

    fun suggestFromFolderName(folderName: String, fallbackYear: Int = Calendar.getInstance().get(Calendar.YEAR)): SmsArchivePeriodSelection {
        val normalized = folderName.lowercase(Locale.ROOT)
        val year = Regex("(?<!\\d)(?:19|20|21)\\d{2}(?!\\d)")
            .find(normalized)?.value?.toIntOrNull()
        val namedMonth = monthAliases.indexOfFirst { aliases ->
            aliases.any { alias -> normalized.contains(alias.lowercase(Locale.ROOT)) }
        }.takeIf { it >= 0 }?.plus(1)
        val numberedMonth = Regex("(?:شهر|month|m)[ _-]*([0-1]?[0-9])", RegexOption.IGNORE_CASE)
            .find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 1..12 }
        val compactMonth = Regex("(?<!\\d)(?:19|20|21)\\d{2}[-_ /.]+(0?[1-9]|1[0-2])(?!\\d)")
            .find(normalized)?.groupValues?.getOrNull(1)?.toIntOrNull()
        return SmsArchivePeriodSelection(
            year = year ?: fallbackYear,
            month = namedMonth ?: numberedMonth ?: compactMonth
        )
    }

    fun applyFolderRouting(
        items: List<SmsFolderBatchRoute>,
        useCommonPeriod: Boolean,
        commonYear: Int?,
        commonMonth: Int?
    ): List<SmsFolderBatchRoute> = items.map { item ->
        item.copy(
            targetYear = if (useCommonPeriod) commonYear else item.suggestedYear,
            targetMonth = if (useCommonPeriod) commonMonth else item.suggestedMonth
        )
    }
}

object SmsArchiveHierarchyBuilder {
    fun build(archives: List<SmsArchiveOverview>): SmsArchiveHierarchy {
        val general = archives.filter { it.archiveYear == null && !it.isPeriodContainer }
            .sortedWith(compareByDescending<SmsArchiveOverview> { it.updatedAt }.thenByDescending { it.id })
        val years = archives.filter { it.archiveYear != null }
            .groupBy { requireNotNull(it.archiveYear) }
            .map { (year, yearArchives) ->
                val months = yearArchives.groupBy { it.archiveMonth }
                    .map { (month, entries) ->
                        val people = entries.filterNot { it.isPeriodContainer }
                            .sortedWith(compareBy<SmsArchiveOverview> { it.ownerName.orEmpty() }.thenBy { it.name })
                        SmsArchiveMonthGroup(
                            year = year,
                            month = month,
                            archives = people,
                            archiveCount = people.size,
                            messageCount = people.sumOf { it.messageCount }
                        )
                    }
                    .sortedWith(compareBy<SmsArchiveMonthGroup> { it.month == null }.thenBy { it.month ?: 0 })
                SmsArchiveYearGroup(
                    year = year,
                    months = months,
                    archiveCount = months.sumOf { it.archiveCount },
                    messageCount = months.sumOf { it.messageCount }
                )
            }
            .sortedByDescending { it.year }
        return SmsArchiveHierarchy(years = years, generalArchives = general)
    }
}
