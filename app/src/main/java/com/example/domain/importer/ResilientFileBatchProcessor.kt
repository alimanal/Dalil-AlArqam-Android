package com.example.domain.importer

import kotlinx.coroutines.CancellationException

/** One damaged source must not discard successful siblings in a user-selected batch. */
internal data class SkippedImportFile(
    val fileName: String,
    val reason: String
) {
    val displayText: String get() = "$fileName: $reason"
}

internal data class ResilientFileBatchSummary(
    val importedCount: Int,
    val skippedFiles: List<SkippedImportFile>
)

/**
 * Isolates only the source parsing/validation boundary. The import callback deliberately runs
 * outside runCatching: database/storage failures must still fail or retry the durable task.
 */
internal object ResilientFileBatchProcessor {
    suspend fun <Source, Parsed> process(
        sources: List<Source>,
        fileName: (Source) -> String,
        parse: suspend (Source) -> Parsed,
        consume: suspend (Source, Parsed) -> Boolean,
        onStarted: suspend (Source, Int, Int) -> Unit = { _, _, _ -> },
        onSkipped: suspend (Source, Throwable, Int, Int) -> Unit = { _, _, _, _ -> }
    ): ResilientFileBatchSummary {
        var importedCount = 0
        val skippedFiles = ArrayList<SkippedImportFile>()

        sources.forEachIndexed { index, source ->
            onStarted(source, index, sources.size)
            val parsed = runCatching { parse(source) }
            val failure = parsed.exceptionOrNull()
            if (failure != null) {
                if (failure is CancellationException || failure is Error) throw failure
                skippedFiles += SkippedImportFile(
                    fileName = fileName(source),
                    reason = failure.message?.takeIf(String::isNotBlank)
                        ?: failure.javaClass.simpleName
                )
                onSkipped(source, failure, index, sources.size)
                return@forEachIndexed
            }

            // Do not catch this callback: persistence errors are not corrupt-input errors.
            if (consume(source, parsed.getOrThrow())) importedCount++
        }

        return ResilientFileBatchSummary(importedCount, skippedFiles)
    }
}
