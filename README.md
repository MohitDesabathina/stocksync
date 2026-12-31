# StockSync

Keep three simulated storefronts in sync with a PostgreSQL inventory balance. Delay a delivery and apply a newer snapshot first to see how revision checks prevent an old message from restoring sold stock.

[Implementation](src/main/java/stock/Stock.java) · [Tests](src/test/java/stock/CatchUpTest.java) · [Architecture](ARCHITECTURE.md) · [Benchmark](BENCHMARK.md) · [CI runs](https://github.com/MohitDesabathina/stocksync/actions/workflows/ci.yml)

[Regression test](https://github.com/MohitDesabathina/stocksync/blob/2b6a9758946b5f1d5dd84109f958c17becf648c6/src/test/java/stock/CatchUpTest.java#L48) · Replay an older stock update after a newer revision and check that availability cannot move backward to a stale value.

> **Project history.** Published on GitHub in December 2026. The commit history includes reconstructed milestones. [Development notes](STATUS.md) explain the dates and the scope of the tests.

Synthetic data for a trusted local workstation. Keep the database and API private. No user authentication.

## Local workflow
Use Temurin 21.0.13.1+2 via JAVA_HOME or .runtime/jdk. On Windows run setup.bat, verify.bat fast, verify.bat full, then run.bat. Open the loopback port printed by Tomcat. Stop with Ctrl+C. The first setup fetches Maven 3.9.11 and locked dependencies from Maven Central. Supply offline to setup with the verified .runtime/m.zip and .runtime/repo caches. The Maven wrapper always works offline. For a failed checksum, preserve the suspect cache and build from a fresh copy.
On macOS use sh setup.sh, sh verify.sh fast, sh verify.sh full and sh run.sh. macOS not runtime-verified. Native platform coverage depends on the locked database binaries. Windows Lite is the target platform. Docker support is unverified.

The embedded server uses .runtime/data. Back up the directory after shutdown. Preserve the original if startup fails. Check for another instance and restore a known good copy separately. Never force a lock open. Test databases are separate. Reproduce Windows packaging with pwsh -NoProfile -File release.ps1 from a Git working tree with JAVA_HOME set, Git, Edge and PowerShell 7 available. The source archives omit runtime and private logs.

## Walkthrough
Reserve a product on Web, then on Store. Send the highest revision before earlier ones. Amber numbers indicate stale storefronts. Send up to 500 drains the oldest queue items. Reconcile copies canonical quantities and revisions to all existing storefronts without acknowledging pending deliveries. They remain safe to send. Ship consumes inventory. Cancel returns the reservation to availability. The simulation runs only on command.
GET /api/state returns stock, replica health, open reservations and the most recent 60 outstanding snapshots. All POSTs need X-Lab set to local. POST /api/reserve accepts JSON like
```json
{"id":"12345678-1234-4234-a234-123456789012","channel":"Web","sku":"K01","qty":3}
```
Use a stable UUID on retry. POST /api/finish/{id}/SHIPPED or CANCELLED changes a held order once. POST /api/deliver/{id}, /api/drain and /api/repair return the number of applied updates. Expect 400 on malformed values and 409 on incompatible state. Reload after a database outage and verify the reservation before changing an uncertain request.

## Optional local containers
Set STOCK_PG_PASSWORD in the environment. Start docker compose up -d. Use docker compose port postgres 5432 and docker compose port redis 6379, then set STOCK_PG_PORT and STOCK_REDIS_PORT to the corresponding loopback ports for run.bat. Use a dedicated database and trusted machine. Redis contains only synthetic names and is unauthenticated. Tags lack pinned image digests. Tests use embedded PostgreSQL.

## Inventory adjustments
Review signed adjustments against current held and available quantities. POST /api/adjust with id, sku, delta, reason (RECEIPT positive, DAMAGE negative, COUNT either) and expectedVersion. Reuse the same UUID when retrying. GET /api/movements takes sku, offset and limit. Catch up processes at most 500 pending snapshots and applies the newest per channel. Opening balances represent migration time. The CSV contains the filtered page.
