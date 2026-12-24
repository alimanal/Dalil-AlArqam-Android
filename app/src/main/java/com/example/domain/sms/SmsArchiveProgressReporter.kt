package com.example.domain.sms

/**
 * Progress values published by a parallel SMS batch.
 *
 * The active producer index is deliberately not represented here: concurrent producers can
 * report chunks in any order, while these counters describe cumulative, durable batch work.
 */
internal data class SmsArchiveProgressSnapshot(
    val completedFiles: Int = 0,
    val totalFiles: Int = 0,
    val totalRows: Long = 0L,
    val importedRows: Long = 0L,
    val duplicateRows: Long = 0L,
    val excludedRows: Long = 0L,
    val invalidRows: Long = 0L,
    val reviewRows: Long = 0L
)

internal data class SmsArchiveProgressPublication(
    val snapshot: SmsArchiveProgressSnapshot,
    val publishUi: Boolean,
    val publishNotification: Boolean
)

/**
 * Single-writer monotonic progress gate.
 *
 * Every incoming snapshot is merged with the greatest value already observed, so interleaved
 * producers and WorkManager retries can never make a published counter move backwards.
 */
internal class SmsArchiveMonotonicProgressReporter(
    initial: SmsArchiveProgressSnapshot = SmsArchiveProgressSnapshot(),
    private val uiIntervalMs: Long = UI_INTERVAL_MS,
    private val notificationIntervalMs: Long = NOTIFICATION_INTERVAL_MS
) {
    init {
        require(uiIntervalMs > 0L)
        require(notificationIntervalMs > 0L)
    }

    private var current = initial.normalized()
    private var lastUiPublicationAtMs: Long? = null
    private var lastNotificationPublicationAtMs: Long? = null

    fun snapshot(): SmsArchiveProgressSnapshot = current

    fun update(
        candidate: SmsArchiveProgressSnapshot,
        nowMs: Long
    ): SmsArchiveProgressPublication? {
        current = SmsArchiveProgressSnapshot(
            completedFiles = maxOf(current.completedFiles, candidate.completedFiles).coerceAtLeast(0),
            totalFiles = maxOf(current.totalFiles, candidate.totalFiles).coerceAtLeast(0),
            totalRows = maxOf(current.totalRows, candidate.totalRows).coerceAtLeast(0L),
            importedRows = maxOf(current.importedRows, candidate.importedRows).coerceAtLeast(0L),
            duplicateRows = maxOf(current.duplicateRows, candidate.duplicateRows).coerceAtLeast(0L),
            excludedRows = maxOf(current.excludedRows, candidate.excludedRows).coerceAtLeast(0L),
            invalidRows = maxOf(current.invalidRows, candidate.invalidRows).coerceAtLeast(0L),
            reviewRows = maxOf(current.reviewRows, candidate.reviewRows).coerceAtLeast(0L)
        )

        val publishUi = lastUiPublicationAtMs == null ||
            nowMs - lastUiPublicationAtMs!! >= uiIntervalMs
        val publishNotification = lastNotificationPublicationAtMs == null ||
            nowMs - lastNotificationPublicationAtMs!! >= notificationIntervalMs

        if (!publishUi && !publishNotification) return null
        if (publishUi) lastUiPublicationAtMs = nowMs
        if (publishNotification) lastNotificationPublicationAtMs = nowMs

        return SmsArchiveProgressPublication(
            snapshot = current,
            publishUi = publishUi,
            publishNotification = publishNotification
        )
    }

    private fun SmsArchiveProgressSnapshot.normalized() = copy(
        completedFiles = completedFiles.coerceAtLeast(0),
        totalFiles = totalFiles.coerceAtLeast(0),
        totalRows = totalRows.coerceAtLeast(0L),
        importedRows = importedRows.coerceAtLeast(0L),
        duplicateRows = duplicateRows.coerceAtLeast(0L),
        excludedRows = excludedRows.coerceAtLeast(0L),
        invalidRows = invalidRows.coerceAtLeast(0L),
        reviewRows = reviewRows.coerceAtLeast(0L)
    )

    companion object {
        const val UI_INTERVAL_MS = 750L
        const val NOTIFICATION_INTERVAL_MS = 5_000L
    }
}
