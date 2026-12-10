# SQLite large-database benchmark

This required CI benchmark creates a synthetic SQLite source database. It does not read, upload, or modify a user's database.

The current `SqliteScaleBenchmarkTests` fixture measures only:
- Synthetic source-row generation time.
- Resulting SQLite file size.
- Exact phone lookup through an index created inside the synthetic fixture.
- Whether SQLite's query planner uses that original fixture index.

It does **not** call `SqliteDbImporter`, stream all source rows, build the app's external sidecar index, or import rows into Room. Therefore its result is a database-generation and indexed-lookup scale check—not an import-throughput measurement.

The workflow sets `DALEEL_SQLITE_BENCHMARK_ROWS=20000000`. The similarly named `DALEEL_SQLITE_IMPORT_BENCHMARK_ROWS` is not consumed by the current test and is intentionally not configured.

The separate Android instrumentation suite checks SQLCipher credential storage, read-only encrypted-source schema inspection, and encrypted Room database persistence after close/reopen. It does not currently perform a 100,000-row production import. Do not interpret either suite as proof of multi-million-row import speed, 1–7 GB source-file preservation, or physical-device capacity.

All fixtures are synthetic and test-only.
