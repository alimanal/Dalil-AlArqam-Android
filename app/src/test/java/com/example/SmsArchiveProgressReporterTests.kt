package com.example

import com.example.domain.sms.SmsArchiveMonotonicProgressReporter
import com.example.domain.sms.SmsArchiveProgressSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsArchiveProgressReporterTests {

    @Test
    fun interleavedProducerSnapshotsNeverDecreaseAndRespectUiAndNotificationIntervals() {
        val testUiIntervalMs = 350L
        val testNotificationIntervalMs = 500L
        val reporter = SmsArchiveMonotonicProgressReporter(
            uiIntervalMs = testUiIntervalMs,
            notificationIntervalMs = testNotificationIntervalMs
        )
        val published = mutableListOf<SmsArchiveProgressSnapshot>()
        val uiTimes = mutableListOf<Long>()
        val notificationTimes = mutableListOf<Long>()

        val updates = listOf(
            0L to SmsArchiveProgressSnapshot(completedFiles = 0, totalFiles = 4, totalRows = 10),
            100L to SmsArchiveProgressSnapshot(completedFiles = 1, totalFiles = 4, totalRows = 80),
            200L to SmsArchiveProgressSnapshot(completedFiles = 3, totalFiles = 4, totalRows = 160),
            350L to SmsArchiveProgressSnapshot(completedFiles = 2, totalFiles = 4, totalRows = 120),
            500L to SmsArchiveProgressSnapshot(completedFiles = 4, totalFiles = 4, totalRows = 260),
            700L to SmsArchiveProgressSnapshot(completedFiles = 3, totalFiles = 4, totalRows = 240),
            850L to SmsArchiveProgressSnapshot(completedFiles = 4, totalFiles = 4, totalRows = 400)
        )

        updates.forEach { (timeMs, candidate) ->
            val publication = reporter.update(candidate, timeMs)
            publication?.let {
                published += it.snapshot
                if (it.publishUi) uiTimes += timeMs
                if (it.publishNotification) notificationTimes += timeMs
            }
            // Even when rate-limited, the reporter's internal high-water mark advances.
            assertTrue(reporter.snapshot().completedFiles >= candidate.completedFiles.coerceAtMost(4) ||
                reporter.snapshot().completedFiles == 4)
        }

        assertTrue("At least one UI progress value must be emitted.", uiTimes.isNotEmpty())
        assertTrue("At least one foreground notification update must be emitted.", notificationTimes.isNotEmpty())
        assertTrue(published.zipWithNext().all { (left, right) ->
            right.completedFiles >= left.completedFiles &&
                right.totalRows >= left.totalRows &&
                right.importedRows >= left.importedRows &&
                right.duplicateRows >= left.duplicateRows
        })
        assertTrue(uiTimes.zipWithNext().all { (left, right) ->
            right - left >= testUiIntervalMs
        })
        assertTrue(notificationTimes.zipWithNext().all { (left, right) ->
            right - left >= testNotificationIntervalMs
        })
        assertEquals(4, reporter.snapshot().completedFiles)
        assertEquals(400L, reporter.snapshot().totalRows)
    }

    @Test
    fun firstUpdateIsImmediateButSubsequentUiAndNotificationWritesAreRateLimited() {
        val reporter = SmsArchiveMonotonicProgressReporter(uiIntervalMs = 350L, notificationIntervalMs = 500L)
        val first = reporter.update(SmsArchiveProgressSnapshot(totalRows = 1), 1_000L)
        assertNotNull(first)
        assertTrue(first!!.publishUi)
        assertTrue(first.publishNotification)

        assertNull(reporter.update(SmsArchiveProgressSnapshot(totalRows = 2), 1_100L))

        val uiOnly = reporter.update(SmsArchiveProgressSnapshot(totalRows = 3), 1_350L)
        assertNotNull(uiOnly)
        assertTrue(uiOnly!!.publishUi)
        assertFalse(uiOnly.publishNotification)

        val notificationOnly = reporter.update(SmsArchiveProgressSnapshot(totalRows = 4), 1_500L)
        assertNotNull(notificationOnly)
        assertFalse(notificationOnly!!.publishUi)
        assertTrue(notificationOnly.publishNotification)
    }
    @Test
    fun productionDefaultsLimitWorkManagerProgressAndForegroundUpdates() {
        assertEquals(750L, SmsArchiveMonotonicProgressReporter.UI_INTERVAL_MS)
        assertEquals(5_000L, SmsArchiveMonotonicProgressReporter.NOTIFICATION_INTERVAL_MS)
    }

}
