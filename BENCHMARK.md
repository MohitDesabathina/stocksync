# Reservation latency

The [CI workflow](.github/workflows/ci.yml) measures the following operation on a shared GitHub runner.

**Reserve one unit of a contended SKU** · 500 samples from `target/hot.csv`.

Open a successful [workflow run](https://github.com/MohitDesabathina/stocksync/actions/workflows/ci.yml) to see p50, p95 and p99 in milliseconds. The summary sorts nanoseconds and takes one-based rank `ceil(n × p / 100)`. The measurement step also prints the numeric samples in its log. Timing varies with runner load. The check validates the sample count and format, without a latency threshold.

## Historical workstation results

The original raw files are unavailable in this checkout. The figures below describe a separate run and cannot be verified from the new CI timings.

Windows x64 Core i5-12500T, Temurin 21.0.13.1+2, embedded PostgreSQL 14.25, synchronous commit and eight Hikari connections. StockTest.load creates 1,000 held orders and 3,000 pending snapshots, then eight workers submit 500 independent one-unit Web reservations against K01. All write a new revision and three snapshots per transaction. The final 4,500 queued events and 1,500 held units are asserted.

New runs write elapsed nanoseconds in submission order to `target/hot.csv`. Sorted nearest ranks 250, 475 and 495 give p50 14.6296 ms, p95 34.1294 ms, p99 118.3682 ms. Includes lock wait and commit. Excludes worker queue, HTTP and delivery. This is one local run with a contended SKU.

The preload uses a single transaction. All 500 calls in the subsequent parallel phase contribute samples.

## Reproduce locally

After setup, run `verify.bat full` in the project root on Windows. The CSV is generated locally. The original run’s `evidence/hot.csv` is absent from this checkout, so the reported figures are historical and cannot be recomputed from the repository alone. To check a new run, sort the nanoseconds, select one-based ranks `ceil(n × p / 100)` for p = 50, 95 and 99, and divide by 1,000,000 for milliseconds.
