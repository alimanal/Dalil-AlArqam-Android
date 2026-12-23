package com.example

import com.example.data.db.dao.SmsArchiveOverview
import com.example.ui.viewmodel.SmsArchiveHierarchyBuilder
import com.example.domain.sms.SmsArchivePeriod
import com.example.domain.sms.SmsFolderBatchRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsArchivePeriodTests {
    @Test
    fun multipleFoldersCanBeRoutedToOneYearAndMonth() {
        val queued = listOf(
            SmsFolderBatchRoute("a", "أحمد", 2020, 1, 2020, 1),
            SmsFolderBatchRoute("b", "محمد", 2021, 2, 2021, 2)
        )
        val routed = SmsArchivePeriod.applyFolderRouting(
            items = queued,
            useCommonPeriod = true,
            commonYear = 2020,
            commonMonth = 4
        )
        assertEquals(listOf(2020, 2020), routed.map { it.targetYear })
        assertEquals(listOf(4, 4), routed.map { it.targetMonth })
    }

    @Test
    fun folderNamesSuggestDifferentMonthsIndependently() {
        val january = SmsArchivePeriod.suggestFromFolderName("تفريغات شهر 1 لعام 2020")
        val february = SmsArchivePeriod.suggestFromFolderName("تفريغات شهر 2 لعام 2020")
        val arabicDigits = SmsArchivePeriod.suggestFromFolderName("تفريغات شهر ٢ لعام ٢٠٢٠")
        assertEquals(2020, january.year)
        assertEquals(1, january.month)
        assertEquals(2020, february.year)
        assertEquals(2, february.month)
        assertEquals(2020, arabicDigits.year)
        assertEquals(2, arabicDigits.month)

        val routed = SmsArchivePeriod.applyFolderRouting(
            listOf(
                SmsFolderBatchRoute("jan", "تفريغات شهر 1", january.year, january.month, january.year, january.month),
                SmsFolderBatchRoute("feb", "تفريغات شهر 2", february.year, february.month, february.year, february.month)
            ),
            useCommonPeriod = false,
            commonYear = null,
            commonMonth = null
        )
        assertEquals(listOf(1, 2), routed.map { it.targetMonth })
    }

    @Test
    fun folderRoutingSupportsAnnualPeriodAndRejectsNoYearAtPreparationBoundary() {
        val annual = SmsArchivePeriod.suggestFromFolderName("تفريغات سنوية عام 2020")
        assertEquals(2020, annual.year)
        assertEquals(null, annual.month)
        assertEquals("سنة كاملة / بدون شهر", SmsArchivePeriod.monthLabel(null))
    }

    @Test
    fun hierarchyKeepsLegacyArchivesInGeneralAndGroupsPeopleByYearAndMonth() {
        val archives = listOf(
            archive(1, "قديم", null, null, 0, 9),
            archive(2, "مسار أبريل", 2020, 4, 0, 0, isPeriodContainer = true),
            archive(3, "أحمد", 2020, 4, 12, 400),
            archive(4, "محمد", 2020, 4, 8, 200),
            archive(5, "علي", 2020, 1, 6, 90)
        )
        val hierarchy = SmsArchiveHierarchyBuilder.build(archives)
        assertEquals(1, hierarchy.generalArchives.size)
        assertEquals("قديم", hierarchy.generalArchives.single().name)
        assertEquals(2020, hierarchy.years.single().year)
        val april = hierarchy.years.single().months.first { it.month == 4 }
        assertEquals(2, april.archiveCount)
        assertEquals(600L, april.messageCount)
        assertEquals(setOf("أحمد", "محمد"), april.archives.map { it.ownerName }.toSet())
        assertTrue(hierarchy.years.single().months.none { it.archives.any(SmsArchiveOverview::isPeriodContainer) })
    }

    private fun archive(
        id: Long,
        name: String,
        year: Int?,
        month: Int?,
        files: Int,
        messages: Long,
        isPeriodContainer: Boolean = false
    ) = SmsArchiveOverview(
        id = id,
        name = name,
        folderUri = null,
        createdAt = id,
        updatedAt = id,
        ownerName = if (isPeriodContainer) null else name,
        ownerPhone = null,
        fileCount = files,
        messageCount = messages,
        archiveYear = year,
        archiveMonth = month,
        isPeriodContainer = isPeriodContainer
    )
}
