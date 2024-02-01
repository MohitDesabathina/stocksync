# StockSync
1. Reserve, cancel and fulfill from Web, Market or Store against one authoritative stock count. Never oversell under contention. Detect changed retries.
2. Commit an absolute availability snapshot to a transactional outbox with each change. Delayed and duplicate deliveries must converge without version regression. Repair corrupted replicas.
3. Operate through a local console and JSON API, restart with unsent work and replay it. Measure populated hot-SKU latency. Exercise input errors and locks.
4. Use embedded PostgreSQL and memory product cache locally. Allow Docker PostgreSQL and Redis. Retain dependency and release evidence.
