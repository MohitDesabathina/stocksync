package stock;

/** Bounded outbox consumption. The source events are absolute snapshots, never deltas. */
final class CatchUp {
    private CatchUp() {}

    record Result(int processed, int applied, int advanced) {}

    // Claim work in delivery order. Manual delivery takes the same delivery-first
    // lock order. Skip busy replicas, leaving their deliveries pending for retry.
    // Count logical advances separately from the physical updates we coalesce.
    private static final String DRAIN = """
        WITH batch AS MATERIALIZED (
            SELECT id,sku,channel,available,rev
            FROM delivery WHERE NOT sent ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED
        ), targets AS MATERIALIZED (
            SELECT r.sku,r.channel,r.rev
            FROM replica r
            JOIN (SELECT DISTINCT sku,channel FROM batch) b USING(sku,channel)
            ORDER BY r.sku,r.channel FOR NO KEY UPDATE OF r SKIP LOCKED
        ), claimed AS MATERIALIZED (
            SELECT b.*,r.rev previous,p.rev head,p.units-p.held canonical
            FROM batch b JOIN targets r USING(sku,channel) JOIN product p USING(sku)
        ), latest AS (
            SELECT DISTINCT ON (sku,channel) sku,channel,rev,available
            FROM claimed WHERE rev>previous ORDER BY sku,channel,rev DESC
        ), advanced AS (
            UPDATE replica r SET rev=l.rev,available=l.available FROM latest l
            WHERE r.sku=l.sku AND r.channel=l.channel AND r.rev<l.rev
            RETURNING r.sku
        ), acknowledged AS (
            UPDATE delivery d SET sent=true FROM claimed c
            WHERE d.id=c.id AND NOT d.sent RETURNING d.id
        )
        SELECT (SELECT count(*) FROM acknowledged) processed,
               (SELECT count(*) FROM advanced) advanced,
               (SELECT count(*) FROM latest) expected,
               count(*) claimed, count(*) FILTER (WHERE rev>previous) applied,
               count(*) FILTER (WHERE available<0 OR rev<0 OR rev>head OR
                                 (rev=head AND available<>canonical)) invalid
        FROM claimed
        """;

    static Result drain(Stock stock, int limit) {
        if (limit < 1 || limit > 500) throw new IllegalArgumentException("Limit must be 1 to 500");
        return stock.tx.execute(status -> stock.db.queryForObject(DRAIN, (row, ignored) -> {
            // Throw inside the transaction so no deliveries are acknowledged if
            // the selected replica changes fail or the source batch is damaged.
            if (row.getInt("invalid") != 0 || row.getInt("advanced") != row.getInt("expected")
                    || row.getInt("processed") != row.getInt("claimed"))
                throw new Stock.Conflict();
            return new Result(row.getInt("processed"), row.getInt("applied"), row.getInt("advanced"));
        }, limit));
    }
}

