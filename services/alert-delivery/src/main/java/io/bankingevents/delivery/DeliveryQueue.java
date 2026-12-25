package io.bankingevents.delivery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.DeliveryCommand;
import io.bankingevents.contracts.Topics;
import io.bankingevents.delivery.NotificationChannel.Attempt;
import io.bankingevents.delivery.NotificationChannel.Page;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class DeliveryQueue {
    private static final long LEASE_MS = 60_000;

    record Job(String id, long sequence, Page page, String destination, int attempts,
               String status, long completedMs, String token) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;
    private final String destination;

    DeliveryQueue(JdbcTemplate db, ObjectMapper json, Clock clock, @Value("${delivery.mode}") String destination) {
        this.db = db;
        this.json = json;
        this.clock = clock;
        this.destination = destination;
    }

    /** Return to the Kafka container only after a durable insert or a confirmed redelivery. */
    @KafkaListener(topics = Topics.READY, groupId = "alert-delivery")
    public void accept(String message) throws JsonProcessingException {
        DeliveryCommand c = json.readValue(message, DeliveryCommand.class);
        if (c == null || c.situationId() == null || !c.situationId().matches("SIT-[0-9]{1,20}")
                || c.commandId() == null || !c.commandId().matches("[a-zA-Z0-9_:-]{1,128}")
                || c.title() == null || c.title().isBlank() || c.title().length() > 255
                || c.severity() == null || !c.severity().matches("critical|high|medium|low")
                || !validSequence(c)) {
            throw new IllegalArgumentException("Invalid delivery command");
        }
        try {
            db.update("""
                    INSERT INTO delivery_jobs (command_id, situation_id, sequence_no, event_action,
                                               policy_title, severity, destination, due_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, c.commandId(), c.situationId(), c.sequence(), c.action(), c.title(),
                    c.severity(), destination, clock.millis());
        } catch (DuplicateKeyException duplicate) {
            Integer matches = db.queryForObject("""
                    SELECT COUNT(*) FROM delivery_jobs
                    WHERE command_id=? AND situation_id=? AND sequence_no=? AND event_action=?
                      AND policy_title=? AND severity=?
                    """, Integer.class, c.commandId(), c.situationId(), c.sequence(), c.action(), c.title(), c.severity());
            if (!Integer.valueOf(1).equals(matches)) {
                throw new IllegalArgumentException("Lifecycle command has conflicting identifiers or fields");
            }
        }
    }

    private static boolean validSequence(DeliveryCommand c) {
        return ("trigger".equals(c.action()) && c.sequence() == 1)
                || ("acknowledge".equals(c.action()) && c.sequence() == 2)
                || ("resolve".equals(c.action()) && (c.sequence() == 2 || c.sequence() == 3));
    }

    // Attempt N+1 only after N reaches a terminal outcome. Kafka result delivery has its
    // own ordering barrier, so a broker outage never blocks a provider request.
    Optional<Job> claim(boolean reporting) {
        long now = clock.millis();
        String eligible = reporting
                ? "j.outcome <> 'pending' AND (j.sequence_no = 1 OR prev.reported = TRUE)"
                : "j.outcome = 'pending' AND (j.sequence_no = 1 OR prev.outcome <> 'pending')";
        var candidates = db.query("""
                SELECT j.* FROM delivery_jobs j
                LEFT JOIN delivery_jobs prev ON prev.situation_id = j.situation_id
                    AND prev.sequence_no = j.sequence_no - 1
                WHERE j.reported = FALSE AND j.due_ms <= ? AND
                """ + eligible + " ORDER BY j.due_ms, j.command_id LIMIT 8",
                (rs, row) -> new Job(rs.getString("command_id"), rs.getLong("sequence_no"),
                        new Page(rs.getString("situation_id"), rs.getString("event_action"),
                                rs.getString("policy_title"), rs.getString("severity")),
                        rs.getString("destination"), rs.getInt("attempts"), rs.getString("outcome"),
                        rs.getLong("completed_ms"), UUID.randomUUID().toString()), now);

        // Compare-and-set outside the HTTP call. No database connection is held during network I/O.
        for (Job job : candidates) {
            int acquired = db.update("""
                    UPDATE delivery_jobs SET claim_token=?, due_ms=?
                    WHERE command_id=? AND outcome=? AND reported=FALSE AND due_ms<=? AND attempts=?
                    """, job.token(), now + LEASE_MS, job.id(), job.status(), now, job.attempts());
            if (acquired == 1) return Optional.of(job);
        }
        return Optional.empty();
    }

    void complete(Job job, Attempt result, long backoffMs) {
        long now = clock.millis();
        Long completed = result.status().equals("pending") ? null : now;
        db.update("""
                UPDATE delivery_jobs SET attempts=attempts+1, outcome=?, last_error=?, completed_ms=?,
                    claim_token=NULL, due_ms=? WHERE command_id=? AND claim_token=?
                """, result.status(), result.reason(), completed, now + backoffMs, job.id(), job.token());
    }

    void confirmReport(Job job, boolean acknowledged) {
        db.update("""
                UPDATE delivery_jobs SET reported=?, claim_token=NULL, due_ms=?
                WHERE command_id=? AND claim_token=?
                """, acknowledged, clock.millis() + 5_000, job.id(), job.token());
    }
}
