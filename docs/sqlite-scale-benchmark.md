# SQLite scale benchmark

The opt-in CI benchmark creates a synthetic SQLite source and measures:

- Source generation time and file size.
- Bounded keyset scanning into a separate phone-row sidecar index.
- Sidecar index size and rows indexed per second.
- Exact lookup latency through the sidecar index.
- The internal Room staging/publish path using a separately configurable row count.

To run the 20-million-row CI fixture, include `[sqlite-scale-20m]` in the push commit title. The workflow sets:

- `DALEEL_SQLITE_BENCHMARK_ROWS=20000000` for source generation and sidecar indexing.
- `DALEEL_SQLITE_IMPORT_BENCHMARK_ROWS=2000000` for the internal Room import path.

These are separate measurements. A successful 20M sidecar scan does not establish that the full internal import path can import 20M rows within acceptable time or storage limits. The benchmark is synthetic and does not use personal contact data.
