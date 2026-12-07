# SQLite scale benchmark

The opt-in CI benchmark creates a synthetic SQLite source and measures:

- Time required to generate the configured number of synthetic rows.
- Resulting source-file size.
- Exact phone lookup latency through an index created inside the synthetic source fixture.
- Query-plan confirmation that the lookup uses that fixture's original SQLite index.

The current test does not call the production `SqliteDbImporter`, does not scan all source rows in batches, does not create the app's external sidecar index, and does not import records into Room. It is a source-generation and indexed-lookup benchmark only.

The workflow sets `DALEEL_SQLITE_BENCHMARK_ROWS=20000000`. The former `DALEEL_SQLITE_IMPORT_BENCHMARK_ROWS` setting was unused and has been removed.

The Android SQLCipher instrumentation suite is separate. It verifies encrypted credential persistence, read-only inspection of an encrypted SQLite source, and encrypted Room database close/reopen persistence. It currently does not execute a 100,000-row production import.

These synthetic checks do not establish multi-million-row import throughput, preservation of a user's 1–7 GB source file, or physical-device performance. No personal database is read or uploaded.
