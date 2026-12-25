package io.bankingevents.registration;

import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

/** Redis holds short-lived status metadata only. It cannot replay an accepted request. */
@Repository
public class ReceiptStore {
    public record Receipt(String eventId, String state, int attempts) {}
    enum Outcome { ACCEPTED, DUPLICATE, RATE_LIMITED }
    record Reservation(Outcome outcome, Receipt receipt) {}

    // Both keys use the same cluster hash tag. INCR, expiry and the ID reservation
    // are one operation even when multiple HTTP replicas receive the same event.
    private static final DefaultRedisScript<String> RESERVE = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], 1) end
            if count > tonumber(ARGV[1]) then return 'limited' end
            local prior = redis.call('GET', KEYS[2])
            if prior then return prior end
            redis.call('SET', KEYS[2], 'accepted:0', 'EX', 120)
            return 'new'
            """, String.class);

    private final StringRedisTemplate redis;
    private final int limit;

    public ReceiptStore(StringRedisTemplate redis,
                        @Value("${banking.events.events-per-second:250}") int limit) {
        this.redis = redis;
        this.limit = limit;
    }

    Reservation reserve(String bank, String id) {
        String result = redis.execute(RESERVE,
                List.of("registration:{" + bank + "}:rate", key(bank, id)), Integer.toString(limit));
        if (result == null) throw new IllegalStateException("Redis reservation unavailable");
        return switch (result) {
            case "limited" -> new Reservation(Outcome.RATE_LIMITED, null);
            case "new" -> new Reservation(Outcome.ACCEPTED, new Receipt(id, "accepted", 0));
            default -> new Reservation(Outcome.DUPLICATE, decode(id, result));
        };
    }

    Receipt find(String bank, String id) {
        String result = redis.opsForValue().get(key(bank, id));
        return result == null ? null : decode(id, result);
    }

    void release(String bank, String id) {
        redis.delete(key(bank, id));
    }

    void record(String bank, String id, String status, int attempts) {
        redis.opsForValue().set(key(bank, id), status + ":" + attempts, Duration.ofHours(24));
    }

    private static String key(String bank, String id) {
        return "registration:{" + bank + "}:receipt:" + id;
    }

    private static Receipt decode(String id, String value) {
        int split = value.indexOf(':');
        return new Receipt(id, value.substring(0, split), Integer.parseInt(value.substring(split + 1)));
    }
}
