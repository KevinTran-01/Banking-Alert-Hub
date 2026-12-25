package io.bankingevents.delivery;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.DeliveryResult;
import io.bankingevents.contracts.Topics;
import io.bankingevents.delivery.NotificationChannel.Attempt;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class DeliveryWorker {
    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);
    private static final int MAX_ATTEMPTS = 6;
    private static final int BATCH = 20;
    private final DeliveryQueue queue;
    private final NotificationChannel channel;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final String mode;

    DeliveryWorker(DeliveryQueue queue, NotificationChannel channel, KafkaTemplate<String, String> kafka,
                   ObjectMapper json, @Value("${delivery.mode}") String mode) {
        this.queue = queue;
        this.channel = channel;
        this.kafka = kafka;
        this.json = json;
        this.mode = mode;
    }

    @Scheduled(fixedDelay = 300)
    public void deliver() {
        for (int i = 0; i < BATCH; i++) {
            var job = queue.claim(false).orElse(null);
            if (job == null) return;
            Attempt attempt;
            try {
                // Changing modes must never send queued simulation traffic to a real integration.
                attempt = mode.equals(job.destination())
                        ? channel.send(job.page()) : Attempt.failed("destination_changed");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return; // A restarted worker can reclaim the job after the lease expires.
            }
            long delay = 0;
            if (attempt.status().equals("pending")) {
                if (job.attempts() + 1 >= MAX_ATTEMPTS) {
                    attempt = Attempt.failed(attempt.reason());
                } else {
                    long base = Math.max(attempt.minDelayMs(), 2_000L << job.attempts());
                    delay = base + ThreadLocalRandom.current().nextLong(1_000);
                }
            }
            queue.complete(job, attempt, delay);
            if (attempt.status().equals("failed")) {
                log.error("Delivery failed. situation={} action={} reason={}",
                        job.page().situationId(), job.page().action(), attempt.reason());
            }
        }
    }

    @Scheduled(fixedDelay = 500)
    public void report() {
        for (int i = 0; i < BATCH; i++) {
            var job = queue.claim(true).orElse(null);
            if (job == null) return;
            var result = new DeliveryResult(job.id(), job.page().situationId(), job.sequence(),
                    job.status(), job.attempts(), Instant.ofEpochMilli(job.completedMs()));
            try {
                kafka.send(Topics.DELIVERY_RESULTS, result.situationId(), json.writeValueAsString(result))
                        .get(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception error) {
                queue.confirmReport(job, false);
                log.warn("Result publication deferred. situation={} reason={}",
                        result.situationId(), error.getClass().getSimpleName());
                return;
            }
            queue.confirmReport(job, true);
        }
    }
}
