package io.bankingevents.policy;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.bankingevents.contracts.Topics;
import jakarta.annotation.PostConstruct;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.data.mongodb.core.query.Criteria.where;

@Service
class PolicyCatalog {
    private static final Logger log = LoggerFactory.getLogger(PolicyCatalog.class);
    private final Cache<String, Policy> cache = Caffeine.newBuilder()
            .maximumSize(500).expireAfterWrite(Duration.ofMinutes(5)).build();
    private final MongoTemplate mongo;
    private final KafkaTemplate<String, String> kafka;
    private final Clock clock;

    PolicyCatalog(MongoTemplate mongo, KafkaTemplate<String, String> kafka, Clock clock) {
        this.mongo = mongo;
        this.kafka = kafka;
        this.clock = clock;
    }

    @PostConstruct
    void seedMissingRules() {
        for (var rule : Policy.defaults()) {
            if (mongo.findById(rule.id(), Policy.class) != null) continue;
            try {
                mongo.insert(rule);
            } catch (DuplicateKeyException ignored) {
                // A second replica initialized this ID first. Never reset an edited rule.
            }
        }
    }

    List<Policy> list() {
        return mongo.findAll(Policy.class);
    }

    Policy get(String id) {
        return cache.get(id, key -> mongo.findById(key, Policy.class));
    }

    Policy edit(String id, long expectedVersion, Double threshold, Boolean enabled, String actor) {
        if (threshold == null && enabled == null || threshold != null &&
                (!Double.isFinite(threshold) || threshold < 0 || threshold > 1e12)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var query = Query.query(where("_id").is(id).and("version").is(expectedVersion));
        var update = new Update().inc("version", 1).set("updatedBy", actor).set("updatedAt", clock.instant());
        if (threshold != null) update.set("threshold", threshold);
        if (enabled != null) update.set("enabled", enabled);
        Policy saved = mongo.findAndModify(query, update, FindAndModifyOptions.options().returnNew(true), Policy.class);
        if (saved == null) {
            throw new ResponseStatusException(mongo.exists(Query.query(where("_id").is(id)), Policy.class)
                    ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND);
        }
        cache.invalidate(id);
        // MongoDB is authoritative. Invalidation is best effort, with a hard TTL per process.
        try {
            kafka.send(Topics.POLICY_CHANGES, id, id).whenComplete((r, failure) -> {
                if (failure != null) log.warn("Invalidation delayed for rule {} version {}", id, saved.version());
            });
        } catch (RuntimeException unavailable) {
            log.warn("Invalidation unavailable for rule {} version {}", id, saved.version());
        }
        return saved;
    }

    // A unique group per running replica broadcasts changes to every local cache.
    @KafkaListener(topics = Topics.POLICY_CHANGES, groupId = "policy-cache-${random.uuid}",
            properties = "auto.offset.reset=latest")
    void invalidate(String policyId) {
        cache.invalidate(policyId);
    }
}
