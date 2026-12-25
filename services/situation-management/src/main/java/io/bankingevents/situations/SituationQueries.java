package io.bankingevents.situations;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.BankEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
@Transactional(readOnly = true)
public class SituationQueries {
    public record Observation(@JsonUnwrapped BankEvent event, String outcome, String situationId,
                              long policyVersion, double threshold) {}
    public record Detail(@JsonUnwrapped Situation situation, List<Observation> events) {}
    public record Audit(long sequence, String action, String actor, Instant timestamp,
                        Instant publishedAt, String deliveryStatus, Integer providerAttempts) {}
    public record Statistics(long total, long open, long acknowledged, long resolved, long active,
                             long critical, Map<String, Long> bySeverity, Double meanAcknowledgementSeconds,
                             Double meanResolutionSeconds) {}
    public record Snapshot(List<Observation> events, List<Detail> situations, Statistics stats) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;

    public SituationQueries(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    static long parseId(String id) {
        if (id != null && id.matches("SIT-[1-9][0-9]{0,17}")) return Long.parseLong(id.substring(4));
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invalid situation ID");
    }

    public Snapshot snapshot() {
        List<Observation> events = db.query("""
                SELECT * FROM observations ORDER BY arrival_id DESC LIMIT 5000
                """, (rs, row) -> observation(rs));
        return new Snapshot(events, list(), statistics(null, null));
    }

    public List<Detail> list() {
        // Prefer actionable situations when historical data exceeds the read limit.
        List<Situation> rows = db.query("""
                SELECT * FROM situations
                ORDER BY (resolved_ms IS NULL) DESC, last_seen_ms DESC, id DESC LIMIT 500
                """, SituationQueries::situation);
        if (rows.isEmpty()) return List.of();

        // Fetch the latest twenty observations per situation in one more database call.
        Map<Long, List<Observation>> evidence = new HashMap<>();
        String placeholders = String.join(",", Collections.nCopies(rows.size(), "?"));
        db.query("""
                SELECT o.* FROM observations o
                JOIN (
                    SELECT arrival_id, ROW_NUMBER() OVER
                        (PARTITION BY situation_id ORDER BY arrival_id DESC) AS position_no
                    FROM observations WHERE situation_id IN (%s)
                ) ranked ON ranked.arrival_id = o.arrival_id
                WHERE ranked.position_no <= 20 ORDER BY o.arrival_id DESC
                """.formatted(placeholders), (RowCallbackHandler) rs -> {
                    long id = rs.getLong("situation_id");
                    evidence.computeIfAbsent(id, ignored -> new ArrayList<>()).add(observation(rs));
                }, rows.stream().map(Situation::rowId).toArray());
        return rows.stream().map(s -> new Detail(s, evidence.getOrDefault(s.rowId(), List.of()))).toList();
    }

    public Detail detail(long id) {
        Situation situation = find(id, false);
        var events = db.query("""
                SELECT * FROM observations WHERE situation_id = ?
                ORDER BY arrival_id DESC LIMIT 20
                """, (rs, row) -> observation(rs), id);
        return new Detail(situation, events);
    }

    Situation find(long id, boolean forUpdate) {
        String sql = "SELECT * FROM situations WHERE id = ?" + (forUpdate ? " FOR UPDATE" : "");
        return db.query(sql, SituationQueries::situation, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown situation"));
    }

    public List<Audit> audit(long id) {
        find(id, false);
        return db.query("""
                SELECT a.*, o.published_ms, o.result_status, o.provider_attempts
                FROM situation_actions a JOIN notification_outbox o
                  ON a.situation_id = o.situation_id AND a.sequence_no = o.sequence_no
                WHERE a.situation_id = ? ORDER BY a.sequence_no
                """, (rs, row) -> new Audit(rs.getLong("sequence_no"), rs.getString("action_name"),
                rs.getString("actor"), instant(rs, "action_ms"), instant(rs, "published_ms"),
                rs.getString("result_status"), rs.getObject("provider_attempts", Integer.class)), id);
    }

    /** [from, to) is evaluated against first observation time. Each situation contributes once. */
    public Statistics statistics(Instant from, Instant to) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must precede to");
        }
        return db.queryForObject("""
                SELECT COUNT(*) AS total,
                    COUNT(CASE WHEN status = 'open' THEN 1 END) AS open_count,
                    COUNT(CASE WHEN status = 'acknowledged' THEN 1 END) AS acknowledged_count,
                    COUNT(CASE WHEN status = 'resolved' THEN 1 END) AS resolved_count,
                    COUNT(CASE WHEN severity = 'critical' AND status <> 'resolved' THEN 1 END) AS critical_active,
                    COUNT(CASE WHEN severity = 'critical' THEN 1 END) AS critical_count,
                    COUNT(CASE WHEN severity = 'high' THEN 1 END) AS high_count,
                    COUNT(CASE WHEN severity = 'medium' THEN 1 END) AS medium_count,
                    AVG(CASE WHEN acknowledged_ms >= first_seen_ms
                        THEN acknowledged_ms - first_seen_ms END) AS ack_ms,
                    AVG(CASE WHEN resolved_ms >= first_seen_ms
                        THEN resolved_ms - first_seen_ms END) AS resolve_ms
                FROM situations WHERE first_seen_ms >= ? AND first_seen_ms < ?
                """, (rs, row) -> new Statistics(rs.getLong("total"), rs.getLong("open_count"),
                rs.getLong("acknowledged_count"), rs.getLong("resolved_count"),
                rs.getLong("total") - rs.getLong("resolved_count"), rs.getLong("critical_active"),
                Map.of("critical", rs.getLong("critical_count"), "high", rs.getLong("high_count"),
                        "medium", rs.getLong("medium_count")), seconds(rs, "ack_ms"), seconds(rs, "resolve_ms")),
                from == null ? Long.MIN_VALUE : from.toEpochMilli(), to == null ? Long.MAX_VALUE : to.toEpochMilli());
    }

    private Observation observation(ResultSet rs) throws SQLException {
        Long id = rs.getObject("situation_id", Long.class);
        try {
            BankEvent event = json.readValue(rs.getString("event_json"), BankEvent.class);
            return new Observation(event, rs.getString("outcome"), id == null ? null : Situation.externalId(id),
                    rs.getLong("policy_version"), rs.getDouble("threshold_value"));
        } catch (JsonProcessingException failure) {
            throw new SQLException("Invalid stored observation", failure);
        }
    }

    private static Situation situation(ResultSet rs, int row) throws SQLException {
        return new Situation(rs.getLong("id"), rs.getString("bank"), rs.getString("service_name"),
                rs.getString("environment_name"), rs.getString("region"), rs.getString("policy_id"),
                rs.getString("title"), rs.getString("severity"), rs.getString("status"),
                rs.getString("delivery_status"), instant(rs, "first_seen_ms"), instant(rs, "last_seen_ms"),
                instant(rs, "acknowledged_ms"), instant(rs, "resolved_ms"), rs.getLong("event_count"),
                rs.getLong("action_sequence"));
    }

    private static Instant instant(ResultSet rs, String field) throws SQLException {
        long millis = rs.getLong(field);
        return rs.wasNull() ? null : Instant.ofEpochMilli(millis);
    }

    private static Double seconds(ResultSet rs, String field) throws SQLException {
        double millis = rs.getDouble(field);
        return rs.wasNull() ? null : millis / 1000;
    }
}
