package io.bankingevents.registration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.bankingevents.contracts.Topics;
import io.bankingevents.registration.ReceiptStore.Reservation;
import io.bankingevents.registration.RetryOutbox.Lease;
import io.bankingevents.registration.RetryOutbox.Publication;
import java.time.Clock;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

@Service
class RegistrationService {
    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);
    static final int IN_FLIGHT = 128;
    private final Semaphore capacity = new Semaphore(IN_FLIGHT);
    private final ThreadPoolTaskExecutor workers;
    private final ReceiptStore receipts;
    private final ObjectMapper mapper;
    private final KafkaTemplate<String, String> kafka;
    private final RetryOutbox retries;
    private final Clock clock;

    RegistrationService(ThreadPoolTaskExecutor registrationWorkers, ReceiptStore receipts,
                        ObjectMapper mapper, KafkaTemplate<String, String> kafka,
                        RetryOutbox retries, Clock clock) {
        this.workers = registrationWorkers;
        this.receipts = receipts;
        this.mapper = mapper;
        this.kafka = kafka;
        this.retries = retries;
        this.clock = clock;
    }

    // A permit stays held across the Kafka future. Bounding just the worker queue
    // would allow an unbounded number of sends waiting for broker acknowledgements.
    Reservation submit(String bank, String id, JsonNode body) {
        if (!capacity.tryAcquire()) return null;
        boolean handedOff = false;
        try {
            Reservation reservation = receipts.reserve(bank, id);
            if (reservation.outcome() != ReceiptStore.Outcome.ACCEPTED) return reservation;
            try {
                workers.execute(() -> process(bank, id, body));
                handedOff = true;
                return reservation;
            } catch (RejectedExecutionException busy) {
                receipts.release(bank, id);
                return null;
            }
        } finally {
            if (!handedOff) capacity.release();
        }
    }

    private void process(String bank, String id, JsonNode body) {
        Publication publication;
        try {
            var event = EventValidator.validate(body, clock.instant());
            publication = new Publication(bank, id, event.correlationKey(), mapper.writeValueAsString(event));
        } catch (IllegalArgumentException invalid) {
            record(bank, id, "rejected", 0);
            capacity.release();
            return;
        } catch (JsonProcessingException | RuntimeException failure) {
            record(bank, id, "failed", 0);
            capacity.release();
            return;
        }
        publish(publication, null);
    }

    @Scheduled(fixedDelay = 1000)
    void relay() {
        if (!capacity.tryAcquire(RetryOutbox.BATCH)) return;
        int remaining = RetryOutbox.BATCH;
        try {
            for (Lease lease : retries.claim(clock.millis())) {
                remaining--;
                publish(lease.publication(), lease);
            }
        } finally {
            capacity.release(remaining);
        }
    }

    private void publish(Publication p, Lease retry) {
        try {
            // Keep Redis and MySQL work off the Kafka producer's network thread.
            kafka.send(Topics.RAW, p.key(), p.payload())
                    .whenCompleteAsync((result, error) -> complete(p, retry, error == null), workers);
        } catch (RuntimeException sendFailure) {
            complete(p, retry, false);
        }
    }

    private void complete(Publication p, Lease retry, boolean success) {
        int attempts = retry == null ? 1 : retry.attempt();
        try {
            if (retry == null) {
                // Only failed sends enter MySQL. No durable copy exists before the first publish.
                if (!success) retries.store(p, clock.millis());
            } else if (!retries.finish(retry, success, clock.millis())) {
                return; // Another instance recovered this expired lease.
            }

            String state = success ? "published" :
                    attempts >= RetryOutbox.MAX_ATTEMPTS ? "failed" : "retrying";
            record(p.bank(), p.eventId(), state, attempts);
            if (state.equals("failed")) log.error("Publication retry exhausted for bank={}", p.bank());
        } catch (RuntimeException storageFailure) {
            // An existing retry can be reclaimed. A failed initial insert has no such guarantee.
            log.error("Could not persist publication outcome for bank={}, attempt={}", p.bank(), attempts);
            if (retry == null) record(p.bank(), p.eventId(), "failed", attempts);
        } finally {
            capacity.release();
        }
    }

    private void record(String bank, String id, String state, int attempts) {
        try {
            receipts.record(bank, id, state, attempts);
        } catch (RuntimeException unavailable) {
            log.warn("Receipt update unavailable for bank={}, state={}", bank, state);
        }
    }
}
