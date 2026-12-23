package com.example.ui.viewmodel

import com.example.data.db.dao.SmsArchiveOverview

data class SmsArchiveMonthGroup(
    val year: Int,
    val month: Int?,
    val archives: List<SmsArchiveOverview>,
    val archiveCount: Int,
    val messageCount: Long,
    val archiveNote: String? = null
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

/** Projects existing archive rows into the hierarchy without mutating or discarding any row. */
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
                            messageCount = people.sumOf { it.messageCount },
                            archiveNote = entries.firstOrNull { it.isPeriodContainer }?.archiveNote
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
