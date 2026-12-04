package com.example.domain.importer

/**
 * Recoverable storage shortage. The import worker preserves checkpoints and retries after
 * backoff instead of throwing away staged rows that are still valid and resumable.
 */
class ImportInsufficientStorageException(message: String) : Exception(message)
