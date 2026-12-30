package com.example.ui.viewmodel

import com.example.data.db.dao.SmsArchiveOverview
import com.example.data.db.dao.SmsMessageSearchHit

data class SmsArchiveMonthGroup(
    val year: Int,
    val month: Int?,
    val archives: List<SmsArchiveOverview>,
    val archiveCount: Int,
    val messageCount: Long,
    val archiveNote: String? = null,
    val folderName: String? = null
)

data class SmsArchiveYearGroup(
    val year: Int,
    val months: List<SmsArchiveMonthGroup>,
    val archiveCount: Int,
    val messageCount: Long,
    val folderName: String? = null
)

data class SmsArchiveHierarchy(
    val years: List<SmsArchiveYearGroup>,
    val generalArchives: List<SmsArchiveOverview>
)

data class SmsMessageSearchArchiveGroup(
    val archiveId: Long,
    val archiveName: String,
    val results: List<SmsMessageSearchHit>
) {
    val matchCount: Int get() = results.size
}

/** Pure grouping logic: archive cards follow newest-hit order; messages within a card are newest first. */
object SmsMessageSearchGrouping {
    fun group(hits: List<SmsMessageSearchHit>): List<SmsMessageSearchArchiveGroup> =
        hits.groupBy { it.archiveId }
            .map { (archiveId, archiveHits) ->
                SmsMessageSearchArchiveGroup(
                    archiveId = archiveId,
                    archiveName = archiveHits.first().archiveName,
                    results = archiveHits.sortedWith(
                        compareByDescending<SmsMessageSearchHit> { it.timestampMs }
                            .thenByDescending { it.messageId }
                    )
                )
            }
            .sortedByDescending { group ->
                group.results.firstOrNull()?.timestampMs ?: Long.MIN_VALUE
            }
}

/** Projects existing archive rows into the hierarchy without mutating or discarding any row. */
object SmsArchiveHierarchyBuilder {
    fun build(archives: List<SmsArchiveOverview>): SmsArchiveHierarchy {
        val general = archives.filter { it.archiveYear == null && !it.isPeriodContainer }
            .sortedWith(compareByDescending<SmsArchiveOverview> { it.updatedAt }.thenByDescending { it.id })
        val years = archives.filter { it.archiveYear != null }
            .groupBy { requireNotNull(it.archiveYear) }
            .map { (year, yearArchives) ->
                val yearFolderName = yearArchives.firstOrNull {
                    it.isPeriodContainer && it.archiveMonth == null
                }?.name
                val months = yearArchives
                    .filterNot { it.isPeriodContainer && it.archiveMonth == null }
                    .groupBy { it.archiveMonth }
                    .map { (month, entries) ->
                        val people = entries.filterNot { it.isPeriodContainer }
                            .sortedWith(compareBy<SmsArchiveOverview> { it.ownerName.orEmpty() }.thenBy { it.name })
                        SmsArchiveMonthGroup(
                            year = year,
                            month = month,
                            archives = people,
                            archiveCount = people.size,
                            messageCount = people.sumOf { it.messageCount },
                            archiveNote = entries.firstOrNull { it.isPeriodContainer }?.archiveNote,
                            folderName = entries.firstOrNull { it.isPeriodContainer }?.name
                        )
                    }
                    .sortedWith(compareBy<SmsArchiveMonthGroup> { it.month == null }.thenBy { it.month ?: 0 })
                SmsArchiveYearGroup(
                    year = year,
                    months = months,
                    archiveCount = months.sumOf { it.archiveCount },
                    messageCount = months.sumOf { it.messageCount },
                    folderName = yearFolderName
                )
            }
            .sortedByDescending { it.year }
        return SmsArchiveHierarchy(years = years, generalArchives = general)
    }
}
