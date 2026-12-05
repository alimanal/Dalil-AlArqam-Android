# SQLite scale benchmark

The opt-in CI benchmark creates a synthetic SQLite source and measures:

- Source generation time and file size.
- Bounded keyset scanning into a separate phone-row sidecar index.
- Sidecar index size and rows indexed per second.
- Exact lookup latency through the sidecar index.
- The internal Room staging/publish path using a separately configurable row count.

To run the 20-million-row CI fixture, include `[sqlite-scale-20m]` in the push commit title. The workflow sets:

- `DALEEL_SQLITE_BENCHMARK_ROWS=20000000` for source generation and sidecar indexing.
- `DALEEL_SQLITE_IMPORT_BENCHMARK_ROWS=5000000` for the internal Room import path.

These are separate measurements. A successful 20M sidecar scan does not establish that the full internal import path can import 20M rows within acceptable time or storage limits. The benchmark is synthetic and does not use personal contact data.


## SQLCipher-backed production import benchmark

The Android instrumentation benchmark exercises the real SQLCipher Room helper factory
on an Android emulator rather than the unencrypted Robolectric database used by the
unit-test scale fixture.

To run it, include `[sqlcipher-scale]` in the push commit title. It imports a
synthetic 100,000-row source into an encrypted Room database, checks the stored row
count and encrypted file header, closes the database, and reopens it with the same
key to verify persistence. The CI log reports:

- `DALEEL_SQLCIPHER_IMPORT_SCALE` row count, database/WAL/SHM bytes, elapsed time,
  and records per second.

This is a correctness and baseline performance check on an emulator, not a 36M-row
capacity test and not a prediction of physical-device performance. Increase the
fixture only after checking emulator disk headroom and the baseline result. The
benchmark uses synthetic records and a random test-only key; it does not use or
modify user data.
