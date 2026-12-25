package io.bankingevents.registration;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Leases expire so that another instance can recover an interrupted relay. */
@Repository
public class RetryOutbox {
    static final int MAX_ATTEMPTS = 6;
    static final int BATCH = 8;
    private static final long LEASE_MS = 120_000;
    record Publication(String bank, String eventId, String key, String payload) {}
    record Lease(Publication publication, int attempt, String token) {}
    private final JdbcTemplate sql;

    public RetryOutbox(JdbcTemplate sql) {
        this.sql = sql;
    }

    void store(Publication publication, long now) {
        sql.update("""
                INSERT INTO publication_retry(bank, event_id, partition_key, payload, attempts, next_try_ms)
                VALUES (?, ?, ?, ?, 1, ?)
                """, publication.bank(), bytes(publication.eventId()), publication.key(),
                publication.payload(), now + 1000);
    }

    List<Lease> claim(long now) {
        List<Lease> candidates = sql.query("""
                SELECT * FROM publication_retry WHERE next_try_ms <= ? ORDER BY next_try_ms LIMIT ?
                """, (rs, i) -> new Lease(new Publication(rs.getString("bank"),
                        new String(rs.getBytes("event_id"), StandardCharsets.US_ASCII),
                        rs.getString("partition_key"), rs.getString("payload")),
                        rs.getInt("attempts") + 1, UUID.randomUUID().toString()), now, BATCH);

        var leases = new ArrayList<Lease>();
        for (Lease lease : candidates) {
            var p = lease.publication();
            int changed = sql.update("""
                    UPDATE publication_retry SET lease_token = ?, next_try_ms = ?
                    WHERE bank = ? AND event_id = ? AND next_try_ms <= ? AND attempts = ?
                    """, lease.token(), now + LEASE_MS, p.bank(), bytes(p.eventId()), now, lease.attempt() - 1);
            if (changed == 1) leases.add(lease);
        }
        return leases;
    }

    boolean finish(Lease lease, boolean success, long now) {
        var p = lease.publication();
        if (success) {
            return sql.update("""
                    DELETE FROM publication_retry WHERE bank = ? AND event_id = ? AND lease_token = ?
                    """, p.bank(), bytes(p.eventId()), lease.token()) == 1;
        }
        Long next = lease.attempt() >= MAX_ATTEMPTS ? null : now + (1000L << (lease.attempt() - 1));
        return sql.update("""
                UPDATE publication_retry SET attempts = ?, next_try_ms = ?, lease_token = NULL
                WHERE bank = ? AND event_id = ? AND lease_token = ?
                """, lease.attempt(), next, p.bank(), bytes(p.eventId()), lease.token()) == 1;
    }

    private static byte[] bytes(String id) {
        return id.getBytes(StandardCharsets.US_ASCII);
    }
}
