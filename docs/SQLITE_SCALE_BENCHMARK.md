# SQLite large-database benchmark

This benchmark is opt-in and uses generated synthetic data only. It does not read or upload a user's database.

The CI workflow runs `SqliteScaleBenchmarkTests` with a 20,000,000-row external SQLite source and a bounded 5,000,000-row internal Room import. It measures source generation, bounded-page scanning, sidecar index construction, indexed phone lookup, and the internal staging/publish/FTS rebuild path.

The benchmark is a scale diagnostic, not a claim that every device will sustain the same throughput. Review the emitted `DALEEL_SQLITE_SCALE` metrics and test result before changing production batch sizes or storage policies.

To run locally, set `DALEEL_SQLITE_BENCHMARK_ROWS=20000000` and `DALEEL_SQLITE_IMPORT_BENCHMARK_ROWS=5000000`, then run `testDebugUnitTest --tests '*SqliteScaleBenchmarkTests'`.
