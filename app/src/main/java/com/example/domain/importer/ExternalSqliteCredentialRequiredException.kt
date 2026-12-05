package com.example.domain.importer

/**
 * A locked encrypted source is a user-action requirement, not a transient worker failure.
 * WorkManager must stop retrying until unlockSource() validates the passphrase and re-enqueues it.
 */
class ExternalSqliteCredentialRequiredException(
    message: String = "قاعدة البيانات مشفرة ومقفلة. افتحها مجدداً لاستكمال الفهرسة."
) : IllegalStateException(message)
