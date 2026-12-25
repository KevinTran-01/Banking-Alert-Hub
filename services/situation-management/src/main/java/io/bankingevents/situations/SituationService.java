package io.bankingevents.situations;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.BankEvent;
import io.bankingevents.contracts.DeliveryCommand;
import io.bankingevents.contracts.DeliveryResult;
import io.bankingevents.contracts.EvaluatedEvent;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SituationService {
    private static final long WINDOW_MS = Duration.ofMinutes(5).toMillis();
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SituationQueries queries;
    private final Clock clock;

    public SituationService(JdbcTemplate db, ObjectMapper json, SituationQueries queries, Clock clock) {
        this.db = db;
        this.json = json;
        this.queries = queries;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void record(EvaluatedEvent evaluation) {
        BankEvent event = evaluation.event();
        long observed = event.timestamp().toEpochMilli();
        byte[] id = event.eventId().getBytes(StandardCharsets.UTF_8);
        // The unique insert claims this event. A rollback removes the claim too.
        try {
            db.update("""
                    INSERT INTO observations
                    (bank, event_id, event_ms, event_json, policy_version, threshold_value, outcome)
                    VALUES (?, ?, ?, ?, ?, ?, 'filtered')
                    """, event.bank(), id, observed, encode(event), evaluation.policyVersion(),
                    evaluation.threshold());
        } catch (DuplicateKeyException duplicate) {
            return;
        }
        if (!evaluation.matched()) return;

        String key = event.correlationKey();
        // MySQL takes an exclusive row lock for both insert and duplicate-update.
        // Serializing on the key closes the race between two first observations.
        db.update("""
                INSERT INTO correlation_locks (group_key) VALUES (?)
                ON DUPLICATE KEY UPDATE group_key = group_key
                """, key);
        var matches = db.queryForList("""
                SELECT id FROM situations
                WHERE group_key = ? AND status <> 'resolved'
                  AND first_seen_ms <= ? AND last_seen_ms >= ?
                ORDER BY last_seen_ms DESC, id DESC LIMIT 1 FOR UPDATE
                """, Long.class, key, observed + WINDOW_MS, observed - WINDOW_MS);

        long situationId;
        if (matches.isEmpty()) {
            situationId = open(evaluation);
            enqueue(queries.find(situationId, false), "trigger", "policy-engine", clock.instant());
        } else {
            // A late bridge joins the most recently active match without merging incident IDs.
            situationId = matches.get(0);
            db.update("""
                    UPDATE situations SET first_seen_ms = LEAST(first_seen_ms, ?),
                        last_seen_ms = GREATEST(last_seen_ms, ?), event_count = event_count + 1
                    WHERE id = ?
                    """, observed, observed, situationId);
        }
        db.update("""
                UPDATE observations SET outcome = ?, situation_id = ?
                WHERE bank = ? AND event_id = ?
                """, matches.isEmpty() ? "opened" : "grouped", situationId, event.bank(), id);
    }

    private long open(EvaluatedEvent evaluation) {
        BankEvent event = evaluation.event();
        var key = new GeneratedKeyHolder();
        db.update(connection -> {
            var insert = connection.prepareStatement("""
                    INSERT INTO situations
                      (group_key, bank, service_name, environment_name, region, policy_id, title, severity,
                       status, delivery_status, first_seen_ms, last_seen_ms, event_count, action_sequence)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'open', 'pending', ?, ?, 1, 1)
                    """, Statement.RETURN_GENERATED_KEYS);
            insert.setString(1, event.correlationKey());
            insert.setString(2, event.bank());
            insert.setString(3, event.service());
            insert.setString(4, event.environment());
            insert.setString(5, event.region());
            insert.setString(6, event.policyId());
            insert.setString(7, evaluation.title());
            insert.setString(8, evaluation.severity());
            insert.setLong(9, event.timestamp().toEpochMilli());
            insert.setLong(10, event.timestamp().toEpochMilli());
            return insert;
        }, key);
        return Objects.requireNonNull(key.getKey()).longValue();
    }

    @Transactional
    public SituationQueries.Detail transition(long id, String action, String actor) {
        Situation current = queries.find(id, true);
        boolean acknowledge = "acknowledge".equals(action) && "open".equals(current.status());
        boolean resolve = "resolve".equals(action) && !"resolved".equals(current.status());
        if (!acknowledge && !resolve) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invalid situation transition");
        }
        Instant now = clock.instant();
        db.update("""
                UPDATE situations SET status = ?, action_sequence = action_sequence + 1,
                  delivery_status = 'pending',
                  acknowledged_ms = COALESCE(?, acknowledged_ms), resolved_ms = ?
                WHERE id = ?
                """, acknowledge ? "acknowledged" : "resolved", acknowledge ? now.toEpochMilli() : null,
                resolve ? now.toEpochMilli() : null, id);
        var detail = queries.detail(id);
        enqueue(detail.situation(), action, actor, now);
        return detail;
    }

    // Lifecycle, audit and notification are committed together. The broker call happens later.
    private void enqueue(Situation s, String action, String actor, Instant at) {
        var command = new DeliveryCommand(s.id() + ":" + s.actionSequence(), s.id(), s.actionSequence(),
                action, s.bank(), s.service(), s.region(), s.environment(), s.title(), s.severity(), at);
        db.update("""
                INSERT INTO situation_actions (situation_id, sequence_no, action_name, actor, action_ms)
                VALUES (?, ?, ?, ?, ?)
                """, s.rowId(), s.actionSequence(), action, actor, at.toEpochMilli());
        db.update("""
                INSERT INTO notification_outbox
                (command_id, situation_id, sequence_no, command_json, next_attempt_ms)
                VALUES (?, ?, ?, ?, ?)
                """, command.commandId(), s.rowId(), s.actionSequence(), encode(command), at.toEpochMilli());
    }

    @Transactional
    public void recordDelivery(DeliveryResult result) {
        if (!Set.of("simulated", "delivered", "failed").contains(result.status())) {
            throw new IllegalArgumentException("Unrecognized delivery status");
        }
        long id = SituationQueries.parseId(result.situationId());
        int updated = db.update("""
                UPDATE notification_outbox SET result_ms = ?, result_status = ?, provider_attempts = ?
                WHERE command_id = ? AND situation_id = ? AND sequence_no = ? AND result_ms IS NULL
                """, result.timestamp().toEpochMilli(), result.status(), result.attempts(),
                result.commandId(), id, result.sequence());
        if (updated == 0) return;
        // Keep historical receipts, but never replace a newer action's delivery status.
        db.update("""
                UPDATE situations SET delivery_status = ? WHERE id = ? AND action_sequence = ?
                """, result.status(), id, result.sequence());
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not encode situation data", failure);
        }
    }
}
