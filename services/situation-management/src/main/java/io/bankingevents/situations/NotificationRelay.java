package io.bankingevents.situations;

import io.bankingevents.contracts.Topics;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class NotificationRelay {
    private static final Logger log = LoggerFactory.getLogger(NotificationRelay.class);
    private record Pending(String commandId, long situationId, String json, int attempts) {}

    private final JdbcTemplate db;
    private final KafkaTemplate<String, String> kafka;
    private final Clock clock;

    public NotificationRelay(JdbcTemplate db, KafkaTemplate<String, String> kafka, Clock clock) {
        this.db = db;
        this.kafka = kafka;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${banking.events.outbox.delay-ms:500}")
    public void publish() {
        // A delayed trigger must block its own acknowledge and resolve, not unrelated traffic.
        var due = db.query("""
                SELECT o.* FROM notification_outbox o
                WHERE o.published_ms IS NULL AND o.next_attempt_ms <= ?
                  AND NOT EXISTS (
                    SELECT 1 FROM notification_outbox earlier
                    WHERE earlier.situation_id = o.situation_id
                      AND earlier.sequence_no < o.sequence_no AND earlier.published_ms IS NULL
                  )
                ORDER BY o.next_attempt_ms, o.command_id LIMIT 25
                """, (rs, row) -> new Pending(rs.getString("command_id"), rs.getLong("situation_id"),
                rs.getString("command_json"), rs.getInt("send_attempts")), clock.millis());

        for (Pending command : due) {
            if (Thread.currentThread().isInterrupted()) return;
            String token = UUID.randomUUID().toString();
            long now = clock.millis();
            // Claim by conditional update so replicas never hold an open transaction over Kafka.
            int claimed = db.update("""
                    UPDATE notification_outbox SET claim_token = ?, next_attempt_ms = ?,
                        send_attempts = send_attempts + 1
                    WHERE command_id = ? AND next_attempt_ms <= ? AND published_ms IS NULL
                    """, token, now + 120_000, command.commandId(), now);
            if (claimed == 0) continue;

            try {
                kafka.send(Topics.READY, Situation.externalId(command.situationId()), command.json())
                        .get(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return; // Allow lease expiry to make the command eligible again.
            } catch (ExecutionException | TimeoutException | RuntimeException failure) {
                long delay = Math.min(60_000L, 1_000L << Math.min(6, command.attempts()));
                db.update("""
                        UPDATE notification_outbox SET next_attempt_ms = ?, claim_token = NULL
                        WHERE command_id = ? AND claim_token = ?
                        """, clock.millis() + delay, command.commandId(), token);
                log.warn("Publish failed for {}. Retry in {} ms ({})",
                        command.commandId(), delay, failure.getClass().getSimpleName());
                continue;
            }

            // A crash after broker acceptance can repeat this command. The ID remains stable.
            db.update("""
                    UPDATE notification_outbox SET published_ms = ?, claim_token = NULL
                    WHERE command_id = ? AND claim_token = ?
                    """, clock.millis(), command.commandId(), token);
        }
    }
}
